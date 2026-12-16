package com.rheinmetal.tianshu.lab.acceptance;

import com.rheinmetal.tianshu.lab.bridge.weaving.LabWeavingProbe;
import com.rheinmetal.tianshu.weaving.contract.*;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload.MessageItemPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMSessionPayload.Action;
import com.rheinmetal.tianshu.weaving.service.*;
import com.rheinmetal.tianshu.weaving.usage.LlmPromptCacheUsage;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

final class WeavingSessionAcceptance {
    private WeavingSessionAcceptance() {}

    static String recovery(LabWeavingProbe p) throws Exception {
        String owner = LabWeavingProbe.PROBE_SOURCE;
        var create = new LLMSessionPayload(Action.CREATE, null, null);
        var invalid = p.sessionAs(owner, new LLMSessionPayload(null, null, null), 30_000);
        checkRecovery(invalid.errorCode(), "LLM_INVALID_SESSION_REQUEST", LLMSessionResultPayload.Recovery.CORRECT_REQUEST);
        var first = p.session(create, 30_000).sessionId();
        var archives = new java.util.ArrayList<String>();
        archives.add(first);
        try {
            p.session(new LLMSessionPayload(Action.CLOSE, first, null), 30_000);
            var second = p.session(create, 30_000).sessionId();
            archives.add(second);
            var resume = new LLMSessionPayload(Action.RESUME, first, null);
            for (var request : List.of(create, resume)) {
                checkRecovery(p.sessionAs(owner, request, 30_000).errorCode(), "LLM_SESSION_LIMIT",
                        LLMSessionResultPayload.Recovery.RELEASE_CAPACITY);
            }
            for (Action action : List.of(Action.READ, Action.RESUME, Action.DELETE)) {
                checkRecovery(p.sessionAs("module.lab.peer", new LLMSessionPayload(action, first, null), 30_000).errorCode(),
                        "LLM_SESSION_NOT_FOUND", LLMSessionResultPayload.Recovery.CHECK_SESSION);
            }
            // Poll RESUME without touching the active session. Expiration should release its only slot.
            long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(80);
            LLMSessionResultPayload restored;
            do {
                Thread.sleep(1000);
                restored = p.sessionAs(owner, resume, 30_000);
                if (restored.errorCode() == null) break;
                checkRecovery(restored.errorCode(), "LLM_SESSION_LIMIT", LLMSessionResultPayload.Recovery.RELEASE_CAPACITY);
            } while (System.nanoTime() < until);
            require(restored.errorCode() == null, "Idle session did not release capacity");
            var list = p.session(new LLMSessionPayload(Action.LIST, null, null), 30_000).sessions();
            require(list.stream().anyMatch(s -> s.sessionId().equals(second)), "Idle archive lost");
            var entry = list.stream().filter(s -> s.sessionId().equals(first)).findFirst().orElseThrow();
            var journal = p.archiveFolder().resolve(entry.creationDate() + "_" + first + ".jsonl");
            var read = new LLMSessionPayload(Action.READ, first, null);
            var user = MessageItemPayload.user("recover");
            var prompt = new LLMPromptRequestPayload("recover", List.of(user), false, false, 64, null);
            checkRecovery(p.sessionPrompt(prompt, 30_000).first(LLMPromptResultPayload.class).errorCode(),
                    "LLM_SESSION_ID_REQUIRED", LLMSessionResultPayload.Recovery.CORRECT_REQUEST);
            for (var bad : List.of(MessageItemPayload.assistant("bad"), MessageItemPayload.system("bad"))) {
                var tool = new LLMPromptRequestPayload("role", List.of(bad), false, false, 64, null).inSession(first);
                checkRecovery(p.sessionPrompt(tool, 30_000).first(LLMPromptResultPayload.class).errorCode(),
                        "LLM_SESSION_INPUT_ROLE", LLMSessionResultPayload.Recovery.CORRECT_REQUEST);
            }
            try (var turn = p.llmService().orElseThrow().sessions().begin(owner, first, List.of(user))) {
                require(turn.messages().equals(List.of(user)) && p.session(read, 30_000).messages().isEmpty(), "Uncommitted history");
                for (Action a : List.of(Action.CLOSE, Action.DELETE)) {
                    checkRecovery(p.sessionAs(owner, new LLMSessionPayload(a, first, null), 30_000).errorCode(),
                            "LLM_SESSION_BUSY", LLMSessionResultPayload.Recovery.WAIT_FOR_TURN);
                }
                checkRecovery(p.sessionPrompt(prompt.inSession(first), 30_000).first(LLMPromptResultPayload.class).errorCode(),
                        "LLM_SESSION_BUSY", LLMSessionResultPayload.Recovery.WAIT_FOR_TURN);
            }
            // Occupy the new, uniquely owned journal path with an empty directory to cause an I/O failure.
            java.nio.file.Files.createDirectory(journal);
            try {
                var failed = p.sessionPrompt(prompt.inSession(first), 30_000).first(LLMPromptResultPayload.class);
                checkRecovery(failed.errorCode(), "LLM_SESSION_STORAGE_FAILED", LLMSessionResultPayload.Recovery.CHECK_STORAGE);
                require(p.session(read, 30_000).messages().isEmpty(), "Failed append changed history");
            } finally {
                java.nio.file.Files.delete(journal);
            }
            require(p.sessionPrompt(prompt.inSession(first), 30_000).first(LLMPromptResultPayload.class).isCompleted(), "I/O retry");
            var committed = p.session(read, 30_000).messages();
            p.session(new LLMSessionPayload(Action.CLOSE, first, null), 30_000);
            java.nio.file.Files.writeString(journal, "{", java.nio.file.StandardOpenOption.APPEND);
            require(p.session(resume, 30_000).messages().equals(committed), "Partial record changed history");
            require(p.sessionPrompt(prompt.inSession(first), 30_000).first(LLMPromptResultPayload.class).isCompleted(), "Tail retry");
            require(java.nio.file.Files.readAllLines(journal).size() == 2 && p.session(read, 30_000).messages().size() == 4,
                    "Recovered journal did not retain both commits");
            return "Capacity=1, idle=1 minute; ownership, busy turn, illegal input, I/O failure, partial tail and successful retries";
        } finally {
            for (String id : archives) p.session(new LLMSessionPayload(Action.DELETE, id, null), 30_000);
        }
    }

    private static void checkRecovery(String actual, String expected, LLMSessionResultPayload.Recovery recovery) {
        require(expected.equals(actual) && LLMSessionResultPayload.recoveryFor(actual) == recovery, "Expected " + expected + ", got " + actual);
    }

    static String service(LabWeavingProbe probe) {
        var service = probe.llmService().orElseThrow();
        String owner = "module.lab.service";
        var tools = List.of(LLMToolSpecPayload.noArguments("lookup", ""));
        var created = service.manageSession(owner, new LLMSessionPayload(Action.CREATE, null, "sys", tools));
        var id = created.sessionId();
        var read = new LLMSessionPayload(Action.READ, id, null);
        var additions = List.of(MessageItemPayload.user("ask"));
        try {
            try (var turn = service.sessions().begin(owner, id, additions)) {
                require(turn.tools().equals(tools) && turn.messages().equals(List.of(MessageItemPayload.system("sys"), additions.get(0))), "Turn history/tools");
                require(service.manageSession(owner, read).messages().equals(created.messages()), "Uncommitted history");
                for (Action action : List.of(Action.CLOSE, Action.DELETE)) {
                    try {
                        service.manageSession(owner, new LLMSessionPayload(action, id, null));
                        throw new IllegalStateException("Active turn permitted " + action);
                    } catch (LlmRequestRejectedException busy) {
                        require("LLM_SESSION_BUSY".equals(busy.code()), busy.code());
                    }
                }
            }
            require(service.manageSession(owner, read).messages().equals(created.messages()), "Abandoned turn changed history");
            var usage = new LLMPromptResultPayload.TokenUsagePayload(10, 3, 13);
            var measurement = service.measuredPrompt(usage);
            require(measurement != null && measurement.promptTokens() == 10 && service.measuredPrompt(LLMPromptResultPayload.TokenUsagePayload.empty()) == null, "Missing vs measured input");
            try (var turn = service.sessions().begin(owner, id, additions)) {
                var assistant = MessageItemPayload.assistant("reply");
                turn.commit(assistant, measurement);
                try {
                    turn.commit(assistant, measurement);
                    throw new IllegalStateException("Duplicate commit succeeded");
                } catch (IllegalStateException closed) {
                    require("LLM_SESSION_TURN_CLOSED".equals(closed.getMessage()), closed.getMessage());
                }
            }
            service.manageSession(owner, new LLMSessionPayload(Action.CLOSE, id, null));
            require(service.manageSession(owner, new LLMSessionPayload(Action.LIST, null, null)).sessions().stream().anyMatch(s -> s.sessionId().equals(id)), "Archive missing");
            require(service.manageSession(owner, new LLMSessionPayload(Action.RESUME, id, null)).messages().size() == 3, "Restore");
            var context = service.manageSession(owner, new LLMSessionPayload(Action.STATUS, id, null)).contextUsage();
            require(context.messageCount() == 3 && measurement.equals(context.lastRequest()), "Restored measurement");
            var cache = new AtomicReference<LlmPromptCacheUsage>();
            var prompt = new LlmPrompt(List.of(LlmChatMessage.user("W-SVC-09")), null, 256, true);
            var blocking = service.chat(prompt, cache::set);
            var split = new LlmPromptCacheUsage(4, 6);
            require(blocking.text().equals("matrix-text") && blocking.thinkingContent().equals("matrix-thought") && split.equals(cache.get()), "Blocking chat");
            cache.set(null);
            var text = new StringBuilder();
            var thought = new StringBuilder();
            var stream = service.chatStream(prompt, text::append, thought::append, cache::set);
            require(blocking.text().contentEquals(text) && stream.text().contentEquals(text)
                    && blocking.thinkingContent().contentEquals(thought) && split.equals(cache.get()), "Streaming chat");
            return "7 session actions; abandon, commit, busy, duplicate commit, measured input, both chat callbacks/cache 4/6; supportsThinkingHistory=" + service.supportsThinkingHistory();
        } finally {
            service.manageSession(owner, new LLMSessionPayload(Action.DELETE, id, null));
        }
    }

    static String measurements(LabWeavingProbe probe) throws Exception {
        var id = probe.session(new LLMSessionPayload(Action.CREATE, null, null), 30_000).sessionId();
        try {
            var status = new LLMSessionPayload(Action.STATUS, id, null);
            var empty = probe.session(status, 30_000).contextUsage();
            require(empty.messageCount() == 0 && empty.lastRequest() == null, "Empty session");
            int count = 0;
            for (String label : List.of("forty", "zero", "missing")) {
                String marker = "W-CON-05/" + label;
                var request = new LLMPromptRequestPayload(marker, List.of(MessageItemPayload.user(marker)), List.of(), null,
                        false, false, 256, null, null, id);
                var result = probe.sessionPrompt(request, 30_000).first(LLMPromptResultPayload.class);
                require(result != null && result.isCompleted(), label);
                var context = probe.session(status, 30_000).contextUsage();
                boolean reported = !label.equals("missing");
                int input = label.equals("forty") ? 40 : 0;
                count += 2;
                require(result.usage().promptTokensReported() == reported && context.messageCount() == count, "Reported count");
                require(context.contextWindowTokens() == 102400 && context.remainingPromptTokens() == Math.max(0, context.promptBudgetTokens() - context.estimatedPromptTokens()), "Remaining context");
                if (reported) {
                    require(context.lastRequest() != null && context.lastRequest().promptTokens() == input
                            && context.lastRequest().windowPercent() == 100.0 * input / 102400, "Exact measurement");
                } else require(context.lastRequest() == null, "Unreported input appeared measured");
                probe.session(new LLMSessionPayload(Action.CLOSE, id, null), 30_000);
                probe.session(new LLMSessionPayload(Action.RESUME, id, null), 30_000);
                require(context.equals(probe.session(status, 30_000).contextUsage()), "Measurement changed on resume");
            }
            return "window=102400; reported 40 (0.0390625%), reported zero, omitted; counts, budget and close/resume checked";
        } finally {
            probe.session(new LLMSessionPayload(Action.DELETE, id, null), 30_000);
        }
    }

    static String byteLimits(LabWeavingProbe p) throws Exception {
        int limit = 8192; // Matching isolated acceptance profile for both byte limits.
        for (boolean stream : List.of(false, true)) {
            for (String label : List.of("exact", "over")) {
                var req = new LLMPromptRequestPayload("size-" + label + "-" + stream, List.of(MessageItemPayload.user("W-CON-04/" + label)),
                        List.of(), null, stream, false, 256, null, null);
                var result = p.advancedPrompt(req, 30_000).first(LLMPromptResultPayload.class);
                require(result != null && (label.equals("exact") ? result.isCompleted()
                        : "LLM_INFERENCE_FAILED".equals(result.errorCode()) && result.errorMessage().contains("REMOTE_LLM_RESPONSE_TOO_LARGE")), "response " + label + "/" + stream);
            }
        }
        var action = new LLMSessionPayload(Action.LIST, null, null);
        var archives = p.session(action, 30_000).sessions();
        String seed = "界";
        var create = new LLMSessionPayload(Action.CREATE, null, seed);
        var sample = p.session(create, 30_000).sessionId();
        var entry = p.session(action, 30_000).sessions().stream().filter(e -> e.sessionId().equals(sample)).findFirst().orElseThrow();
        var base = p.archiveFolder().resolve(entry.creationDate() + "_" + sample + ".json");
        String exact;
        try {
            exact = seed + "a".repeat(Math.toIntExact(limit - java.nio.file.Files.size(base)));
        } finally {
            p.session(new LLMSessionPayload(Action.DELETE, sample, null), 30_000);
        }
        var invalid = p.sessionAs(LabWeavingProbe.PROBE_SOURCE, new LLMSessionPayload(Action.CREATE, null, exact + "a"), 30_000);
        require("LLM_SESSION_RECORD_TOO_LARGE".equals(invalid.errorCode()) && archives.equals(p.session(action, 30_000).sessions()), "oversize CREATE");
        var id = p.session(new LLMSessionPayload(Action.CREATE, null, exact), 30_000).sessionId();
        try {
            var row = p.session(action, 30_000).sessions().stream().filter(e -> e.sessionId().equals(id)).findFirst().orElseThrow();
            var journal = p.archiveFolder().resolve(row.creationDate() + "_" + id + ".jsonl");
            var template = new LLMPromptRequestPayload("size-journal", List.of(MessageItemPayload.user(seed)), List.of(), null, false, false, 256, null, null, id);
            require(p.sessionPrompt(template, 30_000).first(LLMPromptResultPayload.class).isCompleted(), "initial turn");
            var original = java.nio.file.Files.readAllBytes(journal);
            String fits = seed + "a".repeat(limit - original.length);
            var read = new LLMSessionPayload(Action.READ, id, null);
            var history = p.session(read, 30_000).messages();
            for (boolean over : List.of(true, false)) {
                var req = new LLMPromptRequestPayload("size-retry", List.of(MessageItemPayload.user(over ? fits + "a" : fits)), List.of(),
                        null, false, false, 256, null, null, id);
                var result = p.sessionPrompt(req, 30_000).first(LLMPromptResultPayload.class);
                if (over) {
                    require("LLM_SESSION_RECORD_TOO_LARGE".equals(result.errorCode()) && result.usage().promptTokens() == 10
                            && java.util.Arrays.equals(original, java.nio.file.Files.readAllBytes(journal))
                            && history.equals(p.session(read, 30_000).messages()), "oversize turn rollback");
                } else require(result.isCompleted() && java.nio.file.Files.size(journal) == original.length + limit, "exact journal retry");
            }
        } finally {
            p.session(new LLMSessionPayload(Action.DELETE, id, null), 30_000);
        }
        return "8192/8193 UTF-8 bytes: JSON, SSE, CREATE and JSONL. Oversize commit preserved usage, archive prefix and READ; exact retry committed";
    }

    static String replayResponses(LabWeavingProbe probe) throws Exception {
        var tools = List.of(LLMToolSpecPayload.noArguments("first", ""), LLMToolSpecPayload.noArguments("second", ""));
        for (boolean managed : List.of(false, true)) {
            var id = managed ? probe.session(new LLMSessionPayload(Action.CREATE, null, null, tools), 30_000).sessionId() : null;
            try {
                var user = MessageItemPayload.user("W-GEN-03");
                var first = new LLMPromptRequestPayload("responses-open-" + managed, List.of(user), managed ? List.of() : tools,
                        "required", true, true, 256, null, null, id);
                var call = managed ? probe.sessionPrompt(first, 30_000) : probe.advancedPrompt(first, 30_000);
                var result = call.first(LLMPromptResultPayload.class);
                require(result != null && result.isCompleted() && result.text().isEmpty() && result.toolCalls().size() == 2
                        && result.continuation() != null, "Missing response calls or encrypted continuation");
                var history = new java.util.ArrayList<MessageItemPayload>();
                if (!managed) {
                    history.add(user);
                    history.add(result.assistantMessage());
                }
                var calls = result.toolCalls();
                for (int index = calls.size() - 1; index >= 0; index--) {
                    var tool = calls.get(index);
                    history.add(MessageItemPayload.toolResult(tool.id(), tool.name()));
                }
                var next = new LLMPromptRequestPayload("responses-next-" + managed, history, managed ? List.of() : tools,
                        "none", false, false, 256, null, null, id);
                var second = managed ? probe.sessionPrompt(next, 30_000) : probe.advancedPrompt(next, 30_000);
                var done = second.first(LLMPromptResultPayload.class);
                require(done != null && done.isCompleted() && "tool-replay-ok".equals(done.text()), "Wire replay mismatch");
            } finally {
                if (managed) probe.session(new LLMSessionPayload(Action.DELETE, id, null), 30_000);
            }
        }
        for (String missing : List.of("id", "name")) {
            var req = new LLMPromptRequestPayload("bad-call-" + missing, List.of(MessageItemPayload.user("W-GEN-03/" + missing)),
                    tools, "required", false, false, 256, null, null);
            var result = probe.advancedPrompt(req, 30_000).first(LLMPromptResultPayload.class);
            require(result != null && "LLM_INFERENCE_FAILED".equals(result.errorCode())
                    && result.errorMessage().contains("REMOTE_LLM_INVALID_TOOL_CALL"), "Incomplete function_call " + missing);
        }
        return "Two calls, reverse outputs and encrypted reasoning replayed in both modes; missing call_id/name failed";
    }

    static String mediaRestart(LabWeavingProbe p, boolean reading) throws Exception {
        var mark = java.nio.file.Path.of("tianshu-lab", "weaving-media-acceptance.txt");
        var item = new MessageItemPayload("user", "W-CNT-06", "", List.of(), "", null, List.of(
                new LLMContentPart(LLMContentPart.Kind.IMAGE, "", "image/png", "AQ==", "", ""),
                new LLMContentPart(LLMContentPart.Kind.TEXT, "after-image", "", "", "", "")));
        if (!reading) {
            java.nio.file.Files.createDirectories(mark.getParent());
            var id = p.session(new LLMSessionPayload(Action.CREATE, null, null), 30_000).sessionId();
            var req = new LLMPromptRequestPayload("media-write", List.of(item), List.of(), null, false, false, 256, null, null, id);
            var result = p.sessionPrompt(req, 30_000).first(LLMPromptResultPayload.class);
            require(result != null && result.isCompleted(), "Write media");
            p.session(new LLMSessionPayload(Action.CLOSE, id, null), 30_000);
            java.nio.file.Files.write(mark, List.of(id, Long.toString(ProcessHandle.current().pid())));
            return "Write phase only, closed archive " + id;
        }
        var saved = java.nio.file.Files.readAllLines(mark);
        require(saved.size() == 2 && !saved.get(1).equals(Long.toString(ProcessHandle.current().pid())), "Requires a different game process");
        var id = saved.get(0);
        var read = p.session(new LLMSessionPayload(Action.READ, id, null), 30_000);
        require(read.messages().size() == 2 && item.equals(read.messages().get(0)), "Restored media differs");
        require(read.messages().equals(p.session(new LLMSessionPayload(Action.RESUME, id, null), 30_000).messages()), "Resume changed media");
        var req = new LLMPromptRequestPayload("media-check", List.of(MessageItemPayload.user("W-CNT-06/check")),
                List.of(), null, false, false, 256, null, null, id);
        var result = p.sessionPrompt(req, 30_000).first(LLMPromptResultPayload.class);
        require(result != null && result.isCompleted() && "media-restored".equals(result.text()), "Peer did not confirm original media");
        p.session(new LLMSessionPayload(Action.DELETE, id, null), 30_000);
        java.nio.file.Files.delete(mark);
        return "Second game process restored " + id + "; READ, RESUME and upstream history agreed on MIME, data and part order";
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new IllegalStateException(detail);
    }
}
