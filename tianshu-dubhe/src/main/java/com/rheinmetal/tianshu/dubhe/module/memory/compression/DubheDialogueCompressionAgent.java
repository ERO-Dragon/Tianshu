package com.rheinmetal.tianshu.dubhe.module.memory.compression;

import com.rheinmetal.tianshu.dubhe.agent.llm.DubheLlmClient;
import com.rheinmetal.tianshu.dubhe.agent.llm.DubheLlmPrimitiveClient;
import com.rheinmetal.tianshu.dubhe.agent.llm.DubheLlmRequestHandler;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheRunPolicy;
import com.rheinmetal.tianshu.dubhe.DubheTurnCancellation;
import com.rheinmetal.tianshu.dubhe.shared.failure.DubheFailureCause;
import com.rheinmetal.tianshu.dubhe.module.memory.maintenance.DubheMemoryTaskPromptRepository;
import com.rheinmetal.tianshu.dubhe.module.recentdialogue.DubheRawTurn;
import com.rheinmetal.tianshu.dubhe.module.recentdialogue.DubheRawTurnBatch;
import com.rheinmetal.tianshu.protocol.TianshuEnvelope;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptResultPayload;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 压缩子代理：把一段原始对话变成一段摘要。
 *
 * <p><b>它是一个没有工具的代理，不是技能</b>（G3 修正）。压缩只做"读一段、写一段摘要"这一个映射，
 * 技能目录因此恒为空：模型没有可调用的东西，也就不存在"要不要给它工具"的问题。想检索、想整理记忆，
 * 那是另一件事（`knowledge` 一类），不要塞进这里。</p>
 *
 * <p>请求形态固定，为前缀复用准备：{@code system(规则 + schema)} → 上一条摘要 → 本单元原文 → 指令。
 * system 与指令每次逐字节相同，只有中间两段随单元变化，所以同一个世界的连续压缩共享最长前缀。</p>
 *
 * <p>失败不吞：一次调用要么给出解析好的结果，要么给出失败原因（{@link DubheFailureCause}）。调用方
 * 拿原因记账、决定要不要重试；这里不做策略，也不编造摘要——编出来的摘要会让模型在下一次压缩里
 * 把没发生过的事当成发生过。</p>
 */
public final class DubheDialogueCompressionAgent {

    private final DubheLlmClient llmClient;
    private final DubheLlmPrimitiveClient primitiveClient;
    private final DubheMemoryTaskPromptRepository promptRepository;
    private final DubheMemoryCompressionParser parser = new DubheMemoryCompressionParser();
    private final Duration timeout;

    /**
     * @param policy 取时长用的档位；压缩统一用 {@link DubheRunPolicy#deep()}——它本来就是"后台长跑"
     *               的预算表，压缩与 Work 共用一张，两处不会分叉
     */
    public DubheDialogueCompressionAgent(
            DubheLlmClient llmClient,
            DubheLlmPrimitiveClient primitiveClient,
            DubheMemoryTaskPromptRepository promptRepository,
            DubheRunPolicy policy
    ) {
        this.llmClient = Objects.requireNonNull(llmClient, "llmClient");
        this.primitiveClient = Objects.requireNonNull(primitiveClient, "primitiveClient");
        this.promptRepository = promptRepository == null
                ? new DubheMemoryTaskPromptRepository(null, null)
                : promptRepository;
        DubheRunPolicy effective = policy == null ? DubheRunPolicy.deep() : policy;
        this.timeout = Duration.ofMillis(effective.timeoutMillis());
    }

    /** 一次压缩调用的产出：解析结果 + 本次 completion 的 token 数（用于 STM 的记账字段）。 */
    public record Outcome(DubheMemoryCompressionResult result, int completionTokens) {
    }

    /**
     * 三种结束方式，调用方据此决定记不记账：成功给结果，失败给原因，**取消/超时给不了结论，也不算
     * "记忆坏了"**（上游已经不要这次结果，记进失败账本会让玩家听见一句并不存在的故障）。
     */
    public record Attempt(Outcome outcome, DubheFailureCause failure) {

        public static Attempt succeeded(Outcome outcome) {
            return new Attempt(Objects.requireNonNull(outcome, "outcome"), null);
        }

        public static Attempt failed(DubheFailureCause failure) {
            return new Attempt(null, failure == null ? DubheFailureCause.UNKNOWN : failure);
        }

        /** 取消或超时：没有结论，也不该记账。 */
        public static Attempt abandoned() {
            return new Attempt(null, null);
        }

        public boolean ok() {
            return outcome != null;
        }
    }

    /**
     * 压缩一个单元。永远以 {@link Attempt} 结束，从不抛异常：
     * 调用方在后台任务里等它，异常会成为没人接的线程死因。
     */
    public CompletableFuture<Attempt> compact(DubheRawTurnBatch batch, String worldId, String previousSummary) {
        CompletableFuture<Attempt> future = new CompletableFuture<>();
        TianshuEnvelope envelope;
        try {
            envelope = llmClient.submitDetached(request(batch, worldId, previousSummary), new DubheLlmRequestHandler() {
                @Override
                public void onResult(LLMPromptResultPayload payload) {
                    future.complete(classify(payload, batch, worldId));
                }

                @Override
                public void onCancelled(DubheTurnCancellation cancellation) {
                    // 取消不是失败：上游已经决定不要这次结果了，记账会把取消算成"记忆坏了"。
                    future.complete(Attempt.abandoned());
                }
            }, timeout);
        } catch (RuntimeException rejected) {
            return CompletableFuture.completedFuture(Attempt.failed(DubheFailureCause.UNKNOWN));
        }
        return future.orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
                .exceptionally(error -> {
                    llmClient.cancelRequest(envelope.envelopeId(),
                            DubheTurnCancellation.expired("AX memory compression timed out"));
                    return Attempt.abandoned();
                });
    }

    private Attempt classify(LLMPromptResultPayload payload, DubheRawTurnBatch batch, String worldId) {
        String text = payload == null || payload.text() == null ? "" : payload.text().strip();
        if (payload == null || !payload.isCompleted() || text.isBlank()) {
            // 把"为什么没成"交给词表：压缩失败的原因和对话失败是同一套原因。
            return Attempt.failed(DubheFailureCause.classify(
                    payload == null ? null : payload.errorCode(),
                    payload == null ? null : payload.errorMessage()
            ));
        }
        DubheMemoryCompressionResult result = parser.parse(text, batch);
        return Attempt.succeeded(new Outcome(result, completionTokenCount(payload, result.summary())));
    }

    private LLMPromptRequestPayload request(DubheRawTurnBatch batch, String worldId, String previousSummary) {
        List<DubheRawTurn> turns = batch.turns();
        StringBuilder rendered = new StringBuilder();
        for (int index = 0; index < turns.size(); index++) {
            String line = promptRepository.compactTurnLine(turns.get(index), index + 1);
            if (!line.isBlank()) {
                rendered.append(line).append('\n');
            }
        }
        List<LLMPromptRequestPayload.MessageItemPayload> messages = new ArrayList<>();
        String system = promptRepository.compactSystemPrompt();
        if (!system.isBlank()) {
            messages.add(LLMPromptRequestPayload.MessageItemPayload.system(system));
        }
        String previous = promptRepository.compactPreviousSummary(previousSummary);
        if (!previous.isBlank()) {
            // Right after system and before the raw unit: exactly one predecessor summary (G34).
            messages.add(LLMPromptRequestPayload.MessageItemPayload.user(previous));
        }
        if (!rendered.isEmpty()) {
            messages.add(LLMPromptRequestPayload.MessageItemPayload.user(rendered.toString().stripTrailing()));
        }
        String instruction = promptRepository.compactInstruction(worldId, turns.size());
        if (!instruction.isBlank()) {
            messages.add(LLMPromptRequestPayload.MessageItemPayload.user(instruction));
        }
        return new LLMPromptRequestPayload(
                "dubhe.memory.compact." + batch.stmId(),
                messages,
                false,
                false,
                MAX_TOKENS,
                reasoningTier(),
                new LLMPromptRequestPayload.SamplingPayload(TEMPERATURE, null, null, null)
        );
    }

    /**
     * 采样档：压缩是"照着 schema 抄一段结论"，不需要长思维链，但比闲聊要稳一点，
     * 所以基准是 1（次低档）而不是 0；玩家打开增强开关时抬到 2。
     */
    private Integer reasoningTier() {
        return thinkingEnhancement.getAsBoolean() ? 2 : 1;
    }

    private java.util.function.BooleanSupplier thinkingEnhancement = () -> false;

    /** 玩家"多花点思考"的开关；装配时接上，默认关闭。 */
    public void observeThinkingEnhancement(java.util.function.BooleanSupplier switchSource) {
        if (switchSource != null) {
            this.thinkingEnhancement = switchSource;
        }
    }

    private int completionTokenCount(LLMPromptResultPayload payload, String text) {
        int completionTokens = payload == null || payload.usage() == null ? 0 : payload.usage().completionTokens();
        if (completionTokens > 0) {
            return completionTokens;
        }
        OptionalInt counted = primitiveClient.countTokens("dubhe.memory.stm.token", text);
        return counted.orElse(0);
    }

    private static final int MAX_TOKENS = 4096;
    private static final float TEMPERATURE = 0.2F;
}