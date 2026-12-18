# ASR 协议中心使用文档

本文面向需要消费天枢语音识别结果的功能模块和外部模组，只说明 ASR 的稳定跨模块协议，不暴露录音桥、识别引擎、模型下载器或内部 session 实现。

## 1. 当前公开契约

ASR 当前通过协议中心公开四个事件 topic，不提供公共请求 capability：

| 方向 | Topic | PayloadType | Payload | 语义 |
| --- | --- | --- | --- | --- |
| ASR 发布 | `IntakeTopics.INPUT_ASR_SPEECH_ACTIVITY` | `ASR_SPEECH_ACTIVITY` | `AsrSpeechActivityPayload` | 处理后音频中的说话活动状态变化。 |
| ASR 发布 | `IntakeTopics.INPUT_ASR_FINAL_TEXT` | `ASR_TEXT` | `AsrTextPayload` | 已完成且仍属于当前 session 的识别文本。 |
| ASR 发布 | `ProtocolTopics.MODULE_STATUS` | `MODULE_STATUS` | `ModuleStatusPayload` | `module.intake` 的准备、下载、重载和失败状态。 |
| ASR 发布 | `PresenceTopics.ACTIVITY` | `PRESENCE_ACTIVITY` | `PresenceActivityPayload` | 模型加载、识别任务和真实说话活动的产品状态。 |
| ASR 订阅 | `ProtocolTopics.SYSTEM_RUNTIME_INTERRUPT` | `CUSTOM` | `RuntimeInterruptPayload` | 运行时会话中断；不是普通录音控制入口。 |

topic 的信封类型均为 `PacketType.EVENT`。ASR 不通过公共 topic 接收输入控制（开始 / 结束 / 取消），也没有可供外部模块发送 `REQUEST` 的 ASR capability。

调用方应先作为天枢托管模块完成装配，并在模块装配阶段使用 `TianshuModuleAssemblyContext.moduleRuntime()` 提供的 `ModuleRuntimeAccess` 创建自己的 `AbstractProtocolAdapter`。不要从 `TianshuCoreManager` 获取完整协议运行时，也不要长期缓存其他模块的 adapter；订阅与清理应跟随调用方自己的模块生命周期。

## 2. 为什么没有公共麦克风控制请求

开始或结束语音采集不是普通跨模块业务调用，它涉及玩家输入意图、当前输入焦点、客户端权限、麦克风所有权和 ASR readiness。

同一宿主内的客户端按键层通过 `AsrInputService` 提交这些意图；设置页通过 `AsrModelService` 管理模型和预览。这两个 Java 接口是宿主内窄端口，不是跨模块协议，也不构成外部模组兼容承诺。

外部模块不得通过反射、服务表或直接持有 `AsrController / AudioCaptureService / AsrEngine` 来启动录音。如果以后需要开放受控输入请求，必须新增明确的 capability、不可变 payload、权限策略和生命周期响应，并先更新本文；不能复用 `SYSTEM.RUNTIME_INTERRUPT` 反向模拟控制。

## 3. 订阅最终识别文本

模块适配器可以按下面的方式订阅：

```java
public void subscribeAsrFinalText(EnvelopeHandler handler) {
    subscribeTopic(
        IntakeTopics.INPUT_ASR_FINAL_TEXT,
        PayloadType.of("ASR_TEXT"),
        AsrTextPayload.class,
        BrokerType.STATELESS_FAST_PATH,
        EnumSet.of(PacketType.EVENT),
        Priority.LOW,
        CompletionPolicy.AUTO_COMPLETE_ON_RETURN,
        handler,
        defaults()
    );
}
```

`AsrTextPayload` 字段：

| 字段 | 类型 | 语义 |
| --- | --- | --- |
| `text` | `String` | ASR 当前交给下游的完整识别文本。ASR 不做 wake word 截断或 owner 判断。 |
| `rawText` | `String` | ASR 原始文本；当前通常与 `text` 相同，下游不得假定永远相同。 |
| `turnId` | `int` | 当前 ASR controller/runtime 实例内单调递增的识别结果序号；运行时重建后可能重新从零开始。 |
| `sessionId` | `long` | 输入会话标识，用于丢弃旧流结果并与后续链路关联。 |
| `inputMode` | `String` | 当前可能为 `push_to_talk`、`force_flush` 或 `vad_segment`。调用方应允许未来新增值。 |
| `createdAt` | `long` | ASR 发布结果时的 epoch millis。 |

消费要求：

- 不要只用 `turnId` 做全局唯一键；应至少结合 `sessionId`。
- 不要把 `inputMode` 当作固定 enum 反序列化；未知值应按普通 ASR 文本处理。
- 对话 owner 仲裁应消费 IR/IA 的结构化输出，不应由外部模块直接监听 ASR 文本抢占开放对话。
- handler 中不得执行模型推理、网络请求、文件 IO 或长任务；需要继续处理时提交到协议中心受控 execution lane。

`IntakeTopics.INPUT_ASR_FINAL_TEXT` 在协议中心使用 `WAIT_IN_QUEUE` delivery policy，目的是保留有序文本事件。订阅者仍必须尽快返回，不能把协议投递线程当业务工作线程。

当前客户端只支持 PTT：按住语音开关采集音频，松开后进行一次完整识别；没有有效文本的空提交不会发布 `INPUT_ASR_FINAL_TEXT`。连续输入和 VAD 分段入口已封存，调用方不应依赖 `force_flush` 或 `vad_segment` 输入模式。

## 4. 订阅说话活动

```java
public void subscribeAsrSpeechActivity(EnvelopeHandler handler) {
    subscribeTopic(
        IntakeTopics.INPUT_ASR_SPEECH_ACTIVITY,
        PayloadType.of("ASR_SPEECH_ACTIVITY"),
        AsrSpeechActivityPayload.class,
        BrokerType.STATELESS_FAST_PATH,
        EnumSet.of(PacketType.EVENT),
        Priority.LOW,
        CompletionPolicy.AUTO_COMPLETE_ON_RETURN,
        handler,
        defaults()
    );
}
```

`AsrSpeechActivityPayload` 字段：

| 字段 | 类型 | 语义 |
| --- | --- | --- |
| `speaking` | `boolean` | 处理后音频当前是否处于有效说话活动。 |
| `sessionId` | `long` | 对应的输入 session。 |
| `occurredAtMillis` | `long` | 状态变化时间；传入非正值时 payload 会使用当前时间。 |
| `occurredAtNanos` | `long` | 同一运行时内的单调时间，用于与映迹上下文观察时间排序；不能跨进程或重启比较。 |

该事件在 PTT 链路中随按键边界发布：按下开始采集时 `speaking=true`。本轮产生文本时，结束信号由思衡在仲裁给出结果时发布；只有没录到音频、识别失败、取消、运行时打断和模块停止才由 ASR 发布 `speaking=false`。它用于让思衡在开口时冻结世界情境，不代表最终文本已经产生，也不代表启用 VAD 自动分段。需要识别结果时应订阅 `INPUT_ASR_FINAL_TEXT`。topic 使用 `LATEST_ONLY` delivery policy；慢订阅者可能只看到最新状态，不应依靠它统计每一次音频边沿。

## 5. 订阅 ASR 模块状态

所有模块共用 `ProtocolTopics.MODULE_STATUS`，因此订阅者收到 `ModuleStatusPayload` 后必须先检查：

```java
ModuleStatus status = payload.status();
if (!AsrProtocolAdapter.MODULE_ID.equals(status.moduleId())) {
    return;
}
```

`ModuleStatus` 中稳定可用的字段包括 `moduleId`、`statusType`、`messageKey`、`severity`、`updatedAtMillis`、`ttlMillis` 和 `tags`。Common 不携带 fallback 文本；玩家界面必须通过 Client 语言资源解析 `messageKey`，缺失 key 时使用 Client 自己的通用 unavailable 文案。

模型下载状态通过模型服务的 `ModelDownloadProgress` 提供给宿主设置页，字段为 `stage`、`percent`、`downloadedBytes`、`totalBytes` 和 `detailCode`。`stage` 是结构化枚举，Common 不发送自然语言下载标签。

该 topic 使用 `LATEST_ONLY`，适合显示最新 readiness、下载或重载状态，不是完整审计日志。

`MODULE_STATUS` 不驱动映迹 HUD。ASR 另外通过 `PRESENCE.ACTIVITY` 显式发布：

| 活动 ID | 类型 | 边界 |
| --- | --- | --- |
| `asr.model.load` | `LOADING` | `AsrEngine.initialize()` 真正开始至成功、失败或取消。禁用、未配置或未安装模型不伪报加载。 |
| `asr.recognition.<sessionId>` | `PROCESSING_TASK` | PTT 完整识别真正执行期间；并行标记，不改变主状态。 |

PTT 链路会发布 `asr.speech.<sessionId>`（`LISTENING`）：按下开始采集时 STARTED。它会一直保持到这一轮有了仲裁结果——识别、文本修复、仲裁都属于同一轮语音，由思衡在仲裁给出结果时结束（`LISTENING` 是回合级活动，允许解析方结束）。ASR 只在自己的路径上提前结束：没录到音频、识别失败、取消、运行时打断、模块停止。

`LISTENING` 是主状态：它占用 HUD 的主状态槽位，显示聆听文字与图标脉冲；不创建 ASR 文本、不代表 IA 已选择 owner，也不触发 AX 中断。映迹在世界退出时清空这些活动。

## 6. 运行时中断

ASR 订阅 `ProtocolTopics.SYSTEM_RUNTIME_INTERRUPT`，payload 为 `RuntimeInterruptPayload`。它包含：

```java
RuntimeInterruptPayload(
    long sessionId,
    RuntimeInterruptPayload.Reason reason,
    String detail,
    long occurredAtMillis
)
```

ASR 使用 `sessionId` 区分当前输入代次和外部中断：收到不同于当前活动代次的中断时，停止当前输入；收到与当前活动代次相同的事件则视为本模块已经处理过的代次，不重复停止。当前实际生效的中断来源主要是开始新输入时的旧结果失效，以及退出世界或客户端关闭时的资源释放。玩家死亡和维度切换当前不会主动中断 ASR；`Reason` 中的其他值是统一运行时契约的保留语义。普通业务模块不得把它当成“停止 ASR”按钮，也不得伪造其他模块的 session。

## 7. 请求与响应语义

当前听澜没有公共请求能力（能力名归模块自己，`AsrProtocolAdapter` 只声明事件 topic），因此：

- 不要向 ASR topic 发送 `PacketType.REQUEST` 或 `PacketType.COMMAND`。
- 不要为 ASR 最终文本注册 response handler；最终文本是独立事件，不是某个外部请求的回包。
- 不要创建私有 `ASR.RESULT` capability 绕过公开 topic。
- 需要接收识别结果时订阅公开 topic；需要控制宿主输入时通过宿主自身集成层处理玩家意图。

这一区分保证调用方只依赖稳定协议，而 ASR 可以在不破坏外部模块的前提下继续调整录音、模型、线程和 native runtime 实现。

## 8. 生命周期与线程边界

- ASR 音频采集、识别和模型工作在受控后台 lane，不由订阅者在 Minecraft 主线程触发。
- 下载 pause 使用条件等待；resume/cancel 主动唤醒，不进行固定周期轮询。
- ASR 停止时可能不再发布当前 session 的最终文本；调用方不能假设每个 `speaking=true` 都必然对应 final text。
- 模块 destroy 后公开 topic 不再产生新 ASR 事件，订阅者应清理自己的 pending 状态。
- 外部模块不得依赖 `AUDIO_INPUT_STREAM` 队列容量、内部 recognizer 类型或模型目录结构。

## 9. 最小接入检查表

- [ ] 只使用 `ProtocolTopics`、`PayloadType` 和公开 payload 类。
- [ ] final text 处理同时保留 `sessionId` 和 `turnId`。
- [ ] 允许未知 `inputMode`。
- [ ] speech activity 只作为最新活动状态，不作为可靠边沿队列。
- [ ] module status 先过滤 `moduleId == module.intake`。
- [ ] handler 不执行阻塞任务，也不占用 Minecraft 主线程。
- [ ] 不直接访问 ASR controller、engine、audio bridge 或下载器。
- [ ] 不把 runtime interrupt 当普通录音控制接口。
- [ ] 不假设 ASR 提供请求响应 capability。
## 诊断记录

ASR 的结构化诊断由设置页右下角的全局 Debug 开关统一控制。开启后可记录识别原文、输入模式和会话标识；关闭时事件不再进聊天栏，但 WARN/ERROR 仍会落盘（INFO 级进度事件只在开关打开时落盘）。普通运行日志始终写入独立的 `logs/tianshu-diagnostics.log`；文件由 Client 异步集中写入，ASR 不自行创建文件或线程。
