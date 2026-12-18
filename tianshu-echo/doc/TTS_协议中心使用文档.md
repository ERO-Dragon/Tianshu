# TTS 协议中心使用文档

本文只说明外部模块如何通过协议中心使用 TTS。不要直接依赖 `TtsRuntime`、后端或内部 Session 类型。

## 1. 能力和 Topic

| 名称 | Payload | 用途 |
|---|---|---|
| `"TTS_SPEAK"` | `TtsSpeakPayload` | 本地合成并播放。 |
| `"TTS_SYNTHESIZE"` | `TtsSynthesisRequestPayload` | 返回 PCM，不播放。 |
| `"TTS_AUDIO_ACK"` | `TtsAudioAckPayload` | 确认已接管一个纯合成请求的完整 PCM。 |
| `"TTS_CONTROL"` | `TtsControlPayload` | 停止、重载和音色管理。 |
| `TtsTopics.TTS_PLAYBACK` | `TtsPlaybackStatusPayload` | 模块级播放状态。 |
| `TtsTopics.TTS_REQUEST_STATUS` | `TtsRequestStatusPayload` | 单个播放 Session 的状态。 |
| `PresenceTopics.ACTIVITY` | `PresenceActivityPayload` | 模型加载及非 AX 播放、纯合成任务的产品活动。 |

## 1.1 能力状态与外部模块边界

外部模块通过 `RuntimeCapability` 探测 TTS 当前可用范围：

| RuntimeCapability | ready 含义 |
|---|---|
| `TtsRuntimeCapabilities.SYNTHESIS` | 纯合成后端已可用。 |
| `TtsRuntimeCapabilities.PLAYBACK` | 播放运行时已可用。 |
| `TtsRuntimeCapabilities.VOICE_LIBRARY` | 音色加载、导入、卸载可用。 |
| `TtsRuntimeCapabilities.MODEL_MANAGEMENT` | 模型加载状态可用。 |

TTS 禁用时四个能力都标记 failed；模型加载中标记 failed 并在加载完成后转为 ready；综合引擎初始化失败时 `SYNTHESIS` 与 `VOICE_LIBRARY` 为 failed，`PLAYBACK` 与 `MODEL_MANAGEMENT` 仍为 ready。模型预览/重载期间 `SYNTHESIS` 与 `PLAYBACK` 为 failed；模块停止后四个能力都保持 failed。

外部模块的职责边界：

- 音色归外部模块自己管理。模块应当知道自己导入了哪些音色，并自行维护自己的音色标识；TTS 不提供音色列表查询能力。
- 模型选择属于宿主级设置。外部模块不得通过 `RELOAD_MODEL` 切换全局模型，因为该操作会影响所有正在使用 TTS 的模块。
- 外部模块只按 `TtsVoiceOptions.voiceId` 在请求中指定音色，音色所有权仍由协议信封 `sourceId` 决定。

## 2. 播放完整文本

`COMMAND` 必须使用 `DOCUMENT`：

```java
TtsSpeakPayload payload = new TtsSpeakPayload(
        "前方发现敌对生物。",
        0,
        0L,
        TtsPlaybackPlacement.INSERT_AFTER_SENTENCE,
        TtsTextInputMode.DOCUMENT,
        TtsVoiceOptions.defaults()
);

adapter.commandCapability(
        "TTS_SPEAK",
        PayloadType.of("TTS_TEXT"),
        payload
);
```

如果没有业务 Session，`turnId=0`、`sessionId=0L` 即可。TTS 使用协议信封身份区分该文档请求：`sessionId=0` 时每个信封都是一条独立请求，即使它们共享同一个 `traceId`。

## 3. 播放句子流

调用方已经分好句时使用 `SENTENCE_STREAM`。同一 Session 的所有包必须使用相同的正数 `sessionId` 和相同 `turnId`：

```java
TtsSpeakPayload sentence = new TtsSpeakPayload(
        "第一句。",
        turnId,
        sessionId,
        TtsPlaybackPlacement.QUEUE_AFTER_SESSION,
        TtsTextInputMode.SENTENCE_STREAM,
        TtsVoiceOptions.defaults()
);

adapter.submitToCapability(
        "TTS_SPEAK",
        PacketType.STREAM_CHUNK,
        PayloadType.of("TTS_TEXT"),
        sentence
);
```

每个 chunk 是一个完整句子。结束时必须发送：

```java
TtsSpeakPayload end = new TtsSpeakPayload(
        "",
        turnId,
        sessionId,
        TtsPlaybackPlacement.QUEUE_AFTER_SESSION,
        TtsTextInputMode.SENTENCE_STREAM,
        TtsVoiceOptions.defaults()
);

adapter.submitToCapability(
        "TTS_SPEAK",
        PacketType.STREAM_END,
        PayloadType.of("TTS_TEXT"),
        end
);
```

任意文本 chunk 使用 `RAW_TEXT_STREAM`，TTS 会跨包保留空格和未完成句子，并在 `STREAM_END` flush 尾部。只有空字符串会被忽略；包含空白的 chunk（例如词间的一个空格）会进入缓冲，不会被丢弃。

首包冻结 placement、协议优先级和音色选项。后续包不能改变这些值，也不会再次 admission。没有 `STREAM_END` 时，TTS 不猜测 Session 已结束；未结束的流会一直占着活动槽位，直到 `STREAM_END`、`TTS_CONTROL` 停止它，或下一次 TTS 请求触发空闲回收：超过 20 秒没有新包的流按结束处理，缓冲中的残句照常播出、会话以 `COMPLETED` 收尾、身份释放。回收是惰性的——没有新请求时 TTS 仍然继续等待。重复的 `STREAM_END` 是幂等的：在一个已经结束的流上再发结束包不会开启新 Session。

流式 Session 被 placement 或控制取消后，迟到 chunk 会被忽略到该流的 `STREAM_END`；结束包解除屏障后，同一业务 Session 身份才可用于新流。`STOP`/`STOP_CURRENT`/`STOP_SOURCE` 取消一个未结束的流时同样会留下屏障。内部 pending 容量已满时，首包以结构化队列满失败结束，紧急 placement 也不能绕过容量；被拒绝或丢弃的流之后同样只接受到它的结束包。

## 4. 播放策略

| placement | 首包到达时的行为 |
|---|---|
| `DROP_IF_BUSY` | 忙时丢弃整个新 Session。 |
| `QUEUE_AFTER_SESSION` | 进入普通队列；按协议优先级和 FIFO 排序。 |
| `INSERT_AFTER_SESSION` | 当前 Session 完整结束后、普通队列前播放。 |
| `INSERT_AFTER_SENTENCE` | 当前播放句结束后挂起旧 Session并插入。 |
| `CANCEL_SENTENCE_AND_PLAY` | 取消当前句，保留旧 Session 后续句子。 |
| `CANCEL_SESSION_AND_PLAY` | 取消当前 Session 全部剩余内容。 |

嵌套插入按媒体焦点栈恢复。C 插入 B、B 插入 A 时，恢复顺序为 C、B、A。

## 5. 音色、语速和 speaker

请求覆盖统一使用：

```java
TtsVoiceOptions voice = new TtsVoiceOptions(
        "module.example:voice",
        1.15F,
        2
);
```

前三项都可为空：

- `voiceId=""`：使用 TTS 全局默认音色。
- `speed=null`：使用模型默认语速。
- `speakerId=null`：使用模型默认 speaker。

控制轴 `controls` 是可选项，仅适用于 ZONOS3 的表达与情绪轴。数值使用设置面板的百分比范围，双向轴为 `-100..100`，单向轴为 `0..100`。传入轴覆盖已保存音色，未传入轴沿用已保存值，显式传入 `0` 会清除该轴。

流式调用应在首包提供整场 Session 要使用的音色与控制值，后续包的音色选项不会更新当前 Session。后续包应使用 `TtsVoiceOptions.defaults()`；需要更换音色或控制值时，应结束当前 Session 并开启新 Session。

显式 `voiceId` 不存在时请求失败，失败码为 `TTS_VOICE_CLONE_UNAVAILABLE`，不会回退成另一声音。

## 6. 纯合成

需要调用方自行接管音频时使用 `TTS_SYNTHESIZE`：

```java
TtsSynthesisRequestPayload payload = new TtsSynthesisRequestPayload(
        "npc-line-001",
        "前方很危险。",
        30_000L,
        new TtsVoiceOptions("", 1.0F, null)
);
```

每个请求只返回一个 `TtsAudioPayload`：`audio` 是该句话或段落的完整 PCM，`sampleRate` 和 `channels` 描述格式。后端可以在内部流式生成，但不会向调用方暴露 PCM 分块或额外的结束包。

收到完整 PCM 后，调用方必须先保留音频并取得其生命周期所有权，再按 `requestId` 发送一次 ACK：

```java
adapter.commandCapability(
        "TTS_AUDIO_ACK",
        PayloadType.of("TTS_AUDIO_ACK"),
        new TtsAudioAckPayload(audio.requestId())
);
```

ACK 必须来自原始 `TTS_SYNTHESIZE` 请求的同一 `sourceId`。未知、重复、已过期或其他来源的 ACK 会被结构化拒绝。

TTS 使用有界的完成交付队列，容量按完整请求计算。队列已满时不会启动更多纯合成；已经接受的待执行请求继续保留，ACK 释放一个请求槽位后再执行下一项，不会因为背压自动取消或丢弃内容。等待 ACK 不占用 TTS 后端线程。

一句话或一段话始终作为一个请求交付。较长文本可以在 TTS 内部按后端上下文能力分组推理并合并，但这些内部边界不会改变对外的一次响应和一次 ACK。

MOSS 单个内部推理块耗尽帧数上限时，若退化出可用语音，TTS 在最后一个长静音（≥1 秒）处截断后照常交付；只有整段都没有可用语音时才以 `GENERATION_LIMIT_REACHED` 失败。该上限只约束内部推理块，不改变调用方提交长段落和一次 ACK 的方式。

同一时刻活跃的纯合成任务必须使用唯一 `requestId`；重复 id 会以 `TTS_INVALID_REQUEST` 拒绝，避免旧任务失去 STOP 身份。`requestId` 为空时 TTS 使用该信封 id 作为请求 id，`TTS_AUDIO` 响应与后续 ACK 都使用它。

`ttlMillis` 是提交到交付的时限：覆盖排队和单句推理。任务在被接受后、交付音频前到期，以 `TTS_EXPIRED` 失败并中断推理，不会中断无关播放或其他纯合成。音频交付后有固定的 15 秒接管窗口，从交付时刻起算，不受推理耗时挤压：窗口内 ACK 正常完成；窗口到期仍未 ACK 时，请求按已交付**完成**，只释放交付槽位，不再对同一请求补发失败，此后的 ACK 以 `TTS_REQUEST_NOT_FOUND` 拒绝。

## 7. capability 完成和播放状态

`TTS_SPEAK` complete 表示请求已通过校验并完成 admission，不表示玩家已经听完。不要通过等待 capability complete 推断播放结束。

`TTS_SYNTHESIZE` 是纯合成任务，不由 TTS 播放。一个请求只交付一份完整 PCM：TTS 会先在内部完成全部文本分组和合成，成功后通过一次 `TTS_AUDIO` 响应交付 `requestId`、PCM16 音频字节、采样率和声道数。调用方收到后自行决定普通播放、背景播放或空间化播放，并负责缓存、播放和销毁。`TTS_AUDIO_ACK` 表示调用方已经接管这份完整音频，不表示已经播放完。

纯合成不存在公开的“完整音频/分片音频”选项。MOSS 内部可以使用分句、分块和流式 codec 来提高性能，但这些内部块不会作为协议响应暴露给调用方。

MOSS 纯合成任务遇到生成退化（连续相同音频码帧、连续全 pad 帧，或尾部持续静音）时，句子本身已经说完，只是提前结束；后端会换一个 Seed 重合成一次，避免把偏短的版本交给调用方。第二次仍退化就交付这次的结果，因为它是有效但被截断的音频，不会因为一次重试失败就让整个请求失败。该兜底只属于 MOSS，不改变 Sherpa 或其他 TTS 后端的公共协议语义。

订阅 `TTS.REQUEST_STATUS` 获取请求级状态：

| 状态 | 含义 |
|---|---|
| `QUEUED` | Session 已 admission。 |
| `PLAYING` | Session 开始实际句子处理。 |
| `COMPLETED` | Session 所有句子播放完成。 |
| `CANCELLED` | Session 被策略、控制或生命周期取消。 |
| `FAILED` | 合成或播放失败。 |

payload 携带稳定的 `requestId/sourceId/sessionId/turnId/failureCode`。`TTS.PLAYBACK` 和 `TTS.REQUEST_STATUS` 服务播放控制、业务观察与诊断，不再由映迹转换为“正在回复”。

`failureCode=GENERATION_LIMIT_REACHED` 表示 MOSS 在单个内部文本块内耗尽生成帧上限，并且整段没有留下可用的语音，本次纯合成没有可交付的结果；调用方按失败结束，不应自行拼接残缺音频。

协议层的失败码只有一个词表：`TTS_` 加上 `TtsFailureCode`，例如 `TTS_QUEUE_FULL`、`TTS_EXPIRED`、`TTS_INVALID_REQUEST`、`TTS_REQUEST_NOT_FOUND`、`TTS_SYNTHESIS_ENGINE_UNAVAILABLE`、`TTS_EMPTY_TEXT`、`TTS_VOICE_CLONE_UNAVAILABLE`、`TTS_GENERATION_LIMIT_REACHED`。

云端后端（可选，见《云端后端接入计划》）另加五个码，玩家在试听处看到的提示由它们决定：`TTS_CLOUD_UNAVAILABLE`（网络不可达）、`TTS_CLOUD_AUTH_FAILED`（令牌被拒或版本过旧）、`TTS_CLOUD_RATE_LIMITED`（限流）、`TTS_CLOUD_TIMEOUT`（超时）、`TTS_CLOUD_INVALID_RESPONSE`（返回的音频无法解析或解码）。载荷类不匹配由协议中心在派发前拒绝，信封进入 `DEAD_LETTERED/PAYLOAD_CLASS_MISMATCH`，不会到达本模块。

TTS 通过 `PRESENCE.ACTIVITY` 公开两类产品活动：

- 模型真实 prepare/reload/use-model 工作期间发布 `tts.model.load / LOADING`。
- 非 `module.ax` 来源的播放请求在进入 `QUEUED/PLAYING` 后发布 `tts.request.<requestId> / PROCESSING_TASK`，在 `COMPLETED/CANCELLED/FAILED` 时结束。
- 非 `module.ax` 来源的纯合成请求在协调器真正开始执行时发布同一格式的 `PROCESSING_TASK`，完成、取消、过期或失败时结束；仅排队或被队列拒绝不会伪报运行。

AX 来源的播放与纯合成请求不重复发布产品活动，因为 AX 已根据 IA delivery 和可见输出边界负责 `THINKING/RESPONDING`。TTS 本身无权把任意音频请求解释为天枢回复。

## 8. 音色注册和 owner

参考音频已在 `config/Tianshu/module/echo/voices/` 时，发送 `LOAD_VOICE`；联动模组从自己的 jar 读取音频字节时，发送 `IMPORT_VOICE`。TTS common 不读取其他模组的资源系统。

```java
TtsControlPayload load = new TtsControlPayload(
        TtsControlPayload.Action.LOAD_VOICE,
        "module.example:voice",
        "sample.wav",
        "参考音频对应文本",
        "load voice"
);
```

协议信封 `sourceId` 是音色 owner。其他模块不能覆盖或卸载这个 id。同一 owner 可以重新加载自己的 id。显式 voiceId 应使用模块命名空间，避免无意义冲突。

`IMPORT_VOICE` 由调用方传入完整音频文件字节；TTS 校验大小并写入 owner 子目录。失败导入不会留下未注册文件。

## 9. 控制

| Action | 行为 |
|---|---|
| `STOP_CURRENT` | 停止当前播放 Session。 |
| `STOP` | requestId 为空时停止全部；非空时停止对应播放或纯合成任务。 |
| `STOP_SOURCE` | 停止真实 sourceId 对应的播放 Session 和纯合成任务。 |
| `RELOAD_MODEL` | 异步重载模型；被拒绝时不会停止任何播放。 |
| `LOAD_VOICE` / `IMPORT_VOICE` | 注册音色。 |
| `UNLOAD_VOICE` / `CLEAR_VOICE_CACHE` | 释放当前 owner 的音色并删除导入产生的音频文件；卸载从未注册的 id 以 `TTS_REQUEST_NOT_FOUND` 失败。 |

模型预览和重载期间，`SYNTHESIS` 与 `PLAYBACK` 能力标记为 failed（此时外部请求会被拒绝），操作结束后恢复；模块停止后四个能力保持 failed，直到下一次 prepare。

预览的还原如果失败（例如预览期间旧模型目录被删掉），引擎会停在预览模型上，而配置仍然指向旧模型。这种情况不会再被伪装成正常：`TtsRuntimeSnapshot.activeModelName()` 报告引擎实际使用的模型，宿主用它和配置比较并提示；下一次成功的加载或重载会把两者重新对齐。

退出世界会停止本轮 Session、纯合成和播放。模块可以复用内部 runtime 与已加载模型以降低重进开销，但重新进入世界一定开启新的运行会话；调用方不能保存或复用旧世界的 envelope、回调或 Session 状态。

## 10. 线程与下载边界

调用方只提交协议请求。TTS 的模型、分句、合成、文件和音频 IO 不在 Minecraft 主线程执行。

模型下载来源不是公共 payload。内置 catalog 负责 Hugging Face repo/revision 文件定位、HF Mirror 降级以及可选归档的直接下载；下载保持 staging、完整性校验、暂停/继续/取消和原子提交。外部模块不要自行拼接或覆盖 TTS 模型 URL。

宿主设置页读取 `ModelDownloadProgress` 的 `stage`、`percent`、`downloadedBytes`、`totalBytes` 和 `detailCode`，再由 Client 语言资源生成可见文案。Common 不再发送自由文本下载标签。

## 11. 诊断

TTS 诊断只进入宿主集中诊断服务。Debug 构建中由设置页右下角的全局 Debug 开关统一控制结构化诊断；普通运行日志和被接受的结构化诊断事件（WARN/ERROR 恒落盘，INFO 仅随开关）统一写入独立的 `logs/tianshu-diagnostics.log`，backend 不创建私有日志文件或线程。正式包不运行 MOSS smoke，也不包含测试 WAV 和生成音频。

## 12. 载荷位置与依赖（2026 修订）

上表出现的载荷类——TtsSpeakPayload、TtsVoiceOptions、TtsTextInputMode、TtsPlaybackPlacement、
TtsControlPayload，以及回响自己的内部类型（TtsAudioPayload、TtsAudioAckPayload、TtsPlaybackState、
TtsPlaybackStatusPayload、TtsRequestStatus、TtsRequestStatusPayload、TtsSynthesisRequestPayload）——
现在都在 com.rheinmetal.tianshu.function.echo.contract，随 `tianshu_echo` 的 jar 发布。

调用方按依赖性质二选一：

- **必须有回响才能工作** → 声明前置依赖（硬依赖 + depend required），直接 import。
- **有回响就多说一句** → 联动接入：compileOnly + mods.toml optional + `InstalledMods.isLoaded("tianshu_echo")`
  守卫 + 单一 bridge 类。完整配方见 doc/architecture/模块架构.md §5 / §8。

舟楫（`tianshu-api` / `core` / `client` / `adapter`）不再持有任何 TTS 载荷。
