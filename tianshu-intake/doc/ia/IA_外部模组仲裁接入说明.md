# IA 外部模组仲裁接入说明

## 1. 接入目标

本文面向希望参与天枢开放对话仲裁的外部模组，包括 NPC、女仆、实体、方块实体、机械装置、物品交互模块、世界事件模块以及其他业务 owner。

外部模组接入 IA 的目标不是直接监听玩家语音，也不是绕过 IA 接管 LLM，而是把自身声明为一个可被 IA 选择的对话参与方，由 IA 统一决定本轮对话归属。

标准链路如下：

```text
IR 修复和结构化玩家输入
  ↓
IA 执行仲裁
  ↓
IA 选择 owner participant
  ↓
IA 定向投递 DialogueDeliveryPayload
  ↓
owner 模组处理本轮对话
  ↓
owner 可选调用 LLM / TTS / 游戏动作
  ↓
owner 释放 session 或延长当前轮处理期限
```

外部模组不得绕过 IA 直接监听 ASR 文本，不得通过公共状态事件获取正文，也不得自行实现对话型 LLM 使用的最终安全边界。

## 2. 职责边界

### 2.1 IA 负责

IA 负责：

- 管理 dialogue participant 注册表。
- 依 claim 来源档、priority 和稳定 participant ID 选择本轮 owner：上下文条件（准星、主手、装备、交互状态）高于醒词。
- 没有硬 claim 时，上一轮中标人的租期未过期就继续归它，否则归**默认承接者**：玩家在听澜设置里从"无 + 声明了 `DEFAULT_OWNER` 的参与者"中选择，从未配置时用出厂默认（天枢）。不做动态评分，也不向参与方索取分值。
- 创建和维护 dialogue session。
- 记录 session owner、turn、processing deadline、状态和释放原因。
- 将对话正文定向投递给当前 owner。
- 发布不含正文的 session 状态事件。
- 校验 session 归属（非 owner 不能控制会话或获取正文）。

### 2.2 外部模组负责

外部模组负责：

- 声明自己的 participant 身份和能力范围。
- 注册接收 IA delivery 的 capability。
- 在收到 delivery 后执行自身业务逻辑。
- 如需调用 LLM，通过协议中心提交 `LLMPromptRequestPayload`，并把 IA delivery 中的正文和上下文组织进 `messages`；需要检索时先请求 `LLM.CACHE_MANAGE`，再把命中条目自己拼进消息（织言不再做 RAG 注入）。
- 在完成、取消、失败、需要延长当前轮处理期限或确认中断时，通过 session control 通知 IA。

### 2.3 LLM 负责

LLM 模块负责：

- 通过协议中心统一接收 `"LLM.REQUEST"`。
- 处理 `PayloadType.of("LLM_PROMPT_REQUEST")` / `LLMPromptRequestPayload`。
- 把消息发给云端端点，按请求返回分片或整段结果。
- 通过协议响应返回 `LLMPromptResultPayload` / `LLMPromptStreamChunkPayload`，由协议中心按原请求 `envelopeId` 路由给请求方登记的响应处理器。

外部模组不需要也不应该绕过协议中心直接访问 LLM 底层实现。对话正文的 owner 归属由 IA 在 delivery 前完成；LLM 只处理 owner 模块提交的推理请求，不参与 owner 判定。

## 3. 注册 participant

每个希望参与开放对话的模组，都需要向 IA 注册一个或多个 `DialogueParticipantDescriptor`。

核心字段：

```java
DialogueParticipantDescriptor(
    String participantId,
    String moduleId,
    String displayName,
    int priority,
    DialogueClaimProfile claimProfile,
    DialogueTriggerGroup triggerGroup,
    String routeCapability,
    DialogueTurnProcessingPolicy turnProcessingPolicy,
    String icon,
    DialogueHoldTier holdTier
)
```

字段语义：

| 字段 | 说明 |
|---|---|
| `participantId` | 模组内部稳定参与方 ID，例如 `maid.default`、`npc.villager_chat`。只在模组内唯一：两个模组可以同名，IA 用 `(moduleId, participantId)` 识别参与方。 |
| `moduleId` | 模组 ID，必须和后续 LLM 请求中的 requester module 一致。 |
| `displayName` | 面向诊断的显示名；HUD 不显示它，伙伴标记只画图标。 |
| `priority` | participant 基础优先级，只在同一 claim 来源档内参与比较。 |
| `claimProfile` | 参与 IA 仲裁的硬命中规则。只有 `WAKE_WORD` 条件会作为仲裁 wake word；`extraWords` 不参与 IA claim。 |
| `triggerGroup` | 该模块的共享语音触发词组，包含 `wakeWords` 与 `extraWords`。`wakeWords` 会进入 ASR/IR 并可参与 IA wake claim；`extraWords` 只用于 IR 的修复与匹配，不参与 IA 仲裁。一个模块当前只应维护一组。 |
| `routeCapability` | IA 选中该 participant 后投递正文的 capability。能力名由模块自定义，但能力契约必须接收标准 `DialogueDeliveryPayload`。 |
| `turnProcessingPolicy` | 当前轮处理期限策略，只约束本轮异步处理，不决定下一轮归属。默认初始窗口为 10 秒，默认绝对上限为 session 创建后 180 秒。 |
| `icon` | 伙伴标记贴图（`namespace:textures/...`）。`.RULES` 参与者必须提供；`DEFAULT_OWNER` 参与者建议提供——玩家把它选成默认承接者时，映迹按"有图标就画"显示它。资源包缺图只记诊断、不画破图。 |
| `holdTier` | 中标租期档位：`20s` / `10s` / `5s` / `0s`。中标后这段租期内、且没有新硬 claim 时，下一轮仍归本 participant；`0s` 表示不持有，每轮都必须靠硬 claim。 |
| `factoryDefaultOwner` | 声明"没配置过默认承接者时默认是我"。只有 `DEFAULT_OWNER` 参与者可以声明；目前只有天枢声明，其他模块声明的意义是"如果玩家没配过、而天枢也没装，就归我"。 |

如果模块参与 IA 仲裁，推荐通过 `DialogueParticipantDescriptor.triggerGroup` 声明本模块的 wake/extra 热词，不要再用同一个 `moduleId` 额外注册一份 `TriggerRegistration`；共享热词注册表按 `moduleId` 覆盖旧值，重复入口会互相踩掉。普通非 IA 语音触发仍可直接使用 `TriggerRegistration`。空 wake word 仍可注册 participant，但不会产生 wake-word claim，也不会注册空触发词。

### 3.1 通过协议 capability 注册

外部模块和其他功能模块统一通过协议中心提交 participant 注册：

```text
"DIALOGUE.PARTICIPANT_REGISTER"
PayloadType.of("DIALOGUE_PARTICIPANT_REGISTER")
DialogueParticipantRegisterPayload
PacketType.COMMAND
```

卸载或停用时提交：

```text
"DIALOGUE.PARTICIPANT_UNREGISTER"
PayloadType.of("DIALOGUE_PARTICIPANT_UNREGISTER")
DialogueParticipantUnregisterPayload
PacketType.COMMAND
```

不要从 module service registry 获取 IA 实现服务，也不要直接持有 IA registry。协议 capability 才是跨模块稳定契约，它负责 payload 校验、生命周期、失败观测和无 IA 组合下的 provider 检查。

如果一个模块注册了多个 participant，模块卸载时应逐个通过 unregister capability 注销，避免 IA 中留下失效 owner。

### 3.2 仲裁入口语义

标准语音主链路由 IR 发布 `IntakeTopics.IR_RESULT / PayloadType.of("IR_RESULT") / IrResultPayload`，IA 订阅该 topic 后完成 owner 判定、session 创建/更新、正文 delivery 和 session 状态事件发布。IR 不定向调用 IA，也不等待仲裁结果。

`DIALOGUE_ARBITRATE` 是 IA 保留给诊断、测试和受信模块的显式服务端口，不是标准 IR 链路。只有确实需要同步获知本次仲裁结论时，才应使用 `REQUEST`，并为原请求 `envelopeId` 注册 `PayloadType.of("DIALOGUE_ARBITRATION_RESULT")` 响应处理器。外部对话参与方通常只需要注册 participant 和 delivery capability，不需要主动提交仲裁请求或消费仲裁结果。

受信输入模块若要为非语音输入调用该入口，应在玩家提交输入时捕获 `DialogueContextFrame`，并将其作为 `DialogueArbitrationRequestPayload.contextFrame` 一并传入。IA 使用请求携带的输入时帧进行 claim 与 delivery，不会以收到请求时最新的交互摘要替代它。帧中的 `contextSnapshot.playerId` 必须与请求 `playerId` 相同，身份不匹配时请求失败。没有游戏上下文时传 `DialogueContextFrame.empty(playerId)`，上下文可用性会保持 `UNKNOWN`。语音请求仍由正数 `sourceSessionId` 关联 ASR 开始时冻结的帧，`contextFrame` 不覆盖这条语音冻结链路。

`DIALOGUE.INTERRUPT` 是语音输入专用的受信端口，只接受 `module.intake`；外部模组不应调用它，只需按 §9.1 订阅 IA 广播的中断请求。

IA capability ready 只表示仲裁服务可响应，不表示已经注册了 owner。当前没有 participant 时，`REQUEST` 返回 `accepted=false / reason=NO_PARTICIPANT`；普通 COMMAND 同样结束为拒绝，不产生玩家提示、Presence 查询、对话 delivery、LLM 或 TTS 请求。IA 内部可以为诊断保留终态 `REJECTED` 审计记录，但不会形成 active session。

## 4. 注册 delivery capability

模组必须注册一个用于接收正文投递的 capability，并把该 capability ID 写入 `DialogueParticipantDescriptor.routeCapability`。

该 capability 应接收：

```text
PayloadType.of("DIALOGUE_DELIVERY")
DialogueDeliveryPayload
PacketType.COMMAND
```

IA 不适配各模组的私有 payload。参与者可以自定义 capability 名，例如 `MAID.DIALOGUE_INPUT`、`CREATE.DIALOGUE_INPUT`，但注册 participant 时 IA 会校验 `routeCapability` 是否已经注册，且是否满足上述公共投递契约。

IA 只有在该 participant 被选为 owner 后，才会把正文定向投递到这个 capability。注册时 IA 会验证 capability 契约；真正 delivery 前还会再次确认 provider 仍然存在，provider 已卸载时本轮 session 不会进入 ACTIVE。

`DialogueDeliveryPayload` 包含：

```java
DialogueDeliveryPayload(
    String sessionId,
    String requestId,
    String playerId,
    String turnId,
    String repairedText,
    String normalizedText,
    List<DialogueEntityRef> matchedEntityRefs,
    DialogueInteractionHints interactionHints,
    DialogueContextSnapshot contextSnapshot,
    long timestampMillis,
    long expireAtMillis,
    Map<String, String> displayNames,
    List<IrObjectMatch> objectMatches,
    List<IrModuleMatch> moduleMatches
)
```

owner 可以读取 `repairedText` / `normalizedText` 并结合上下文决定如何处理。`repairedText` 是 IR 修复后的自然语言正文，例如 `下届合金能做什么` 修复为 `下界合金能做什么`；玩家提到的具名对象只通过 `objectMatches` 提供（`spokenWord` + `registryId`），不应把资源 ID 混入正文。

非 owner 不会收到该 payload。

其中 `repairedText`、`normalizedText`、`objectMatches`、`moduleMatches` 来自 IR 的文本侧结果：`objectMatches` 每个命中对象一条，`moduleMatches` 每个命中触发词一条（带 `kind`：`wake` 满足唤醒词条件，`extra` 只辅助识别）。`matchedEntityRefs`、`interactionHints`、`contextSnapshot`、`displayNames` 全部来自同一份冻结摘要（映迹 `PRESENCE.INTERACTION_CONTEXT` 最近一次推送），不再有第二次采集，所以仲裁不等待上下文，也不会与画面上的预中标人错开。摘要里带着显示名与准星距离，正是为了让 delivery 的措辞仍然说"僵尸"而不是 `minecraft:zombie`；`contextSnapshot.facts` 为空，因为摘要不携带事实行。`matchedEntityRefs` 使用 `DialogueEntityRef`，包含实体 UUID/ref id、实体类型 ID、显示名、距离和是否为准星目标。外部模组不要假设 IR 会在仲裁请求 payload 里提供手持物、身上装备、准星实体、维度或按键状态。

## 5. 处理 delivery

模组收到 `DialogueDeliveryPayload` 后，应执行以下步骤：

```text
1. 检查 payload 类型、sessionId、requestId、expireAtMillis。
2. 根据自身业务构造响应计划。
3. 可选执行游戏动作、固定文本回复、LLM 请求或 TTS 请求。
4. 处理完成后释放 session，或在长任务中延长当前轮处理期限。
```

最小必要校验：

- payload type 必须是 `DIALOGUE_DELIVERY`。
- `sessionId` 不得为空。
- `requestId` 不得为空。
- `expireAtMillis` 未过期。
- delivery capability 必须是该 participant 注册给 IA 的 capability。

这些校验只用于保护模组自己的入口，不代替 IA 与 LLM 的最终安全校验。

## 6. 调用 LLM

如果 owner 需要调用 LLM，应通过协议中心提交 `LLMPromptRequestPayload`。

```text
"LLM.REQUEST"
PayloadType.of("LLM_PROMPT_REQUEST")
LLMPromptRequestPayload
```

对话型请求把 IA delivery 的正文和上下文组织成 `messages`。需要检索时先请求 `LLM.CACHE_MANAGE`，把命中条目自己拼进消息；`LLM.REQUEST` 不再接受 `rag` chunk，也不再做提示词注入。

```java
LLMPromptRequestPayload payload = new LLMPromptRequestPayload(
    delivery.requestId(),
    List.of(
        LLMPromptRequestPayload.MessageItemPayload.system("你是当前 IA owner participant"),
        LLMPromptRequestPayload.MessageItemPayload.user(delivery.repairedText())
    ),
    true,
    false,
    1024,
    new LLMPromptRequestPayload.SamplingPayload(0.7F, null, null, null)
);
```

提交方式：

```text
EnvelopeBuilder.requestCapability(
    ownerModuleId,
    "LLM.REQUEST",
    PayloadType.of("LLM_PROMPT_REQUEST"),
    payload
)
```

LLM 输出不会发布到公共 LLM 文本 topic，而是作为原请求的协议响应返回：

```text
LLMPromptStreamChunkPayload
LLMPromptResultPayload
```

注意：

- `"LLM.REQUEST"` 是当前 LLM 的公共能力入口。
- `LLM_PROMPT_REQUEST` 是当前 LLM 的公共请求 payload 类型。
- 请求不再有 `lane`、优先级、抢占或会话身份字段；对话归属由 IA 在 delivery 前完成，LLM 只负责推理。
- `requestId` 由调用方生成，用于把 result / stream chunk 关联回本轮请求。
- 需要取消时按协议层取消自己的请求信封；LLM 会返回 `CANCELLED` 的结束帧与终态结果。
- 外部模组不要恢复或依赖旧的任务式 LLM 接入口。

## 7. 非对话型 LLM 任务

如果模组调用 LLM 是后台任务，例如摘要、索引、压缩、离线分析，仍然使用同一个 `LLM.REQUEST` 能力：把消息组织进 `messages`，按需决定 `stream`，并由调用方自己管理超时与取消。后台任务不是一种 payload 类型，也不会因此获得任何对话归属。

```java
LLMPromptRequestPayload payload = new LLMPromptRequestPayload(
    "memory-compress",
    messages,
    false,
    false,
    2048,
    new LLMPromptRequestPayload.SamplingPayload(0.3F, null, null, null)
);
```

后台请求不能用于接管当前玩家对话。凡是来自 IA dialogue delivery 并用于回答本轮玩家对话的请求，都必须由当前 owner 模块提交；IA 只认 owner 的 delivery，不读 LLM payload。

## 8. 控制 session

owner 可以通过 IA session control 控制当前 session。

使用：

```text
"DIALOGUE.SESSION_CONTROL"
PayloadType.of("DIALOGUE_SESSION_CONTROL")
```

典型动作包括：

```text
EXTEND_PROCESSING
RELEASE
INTERRUPT_ACK
```

请求中必须携带：

```text
sessionId
requesterModuleId
requesterParticipantId
action
reason
requestedProcessingMillis
```

IA 会校验 requester 是否为当前 session owner。非 owner 控制请求会被拒绝。会话状态迁移由 IA 存储层校验：控制请求若在授权后、应用前被并发终结，会收到 `SESSION_STATE_CHANGED` 失败码；重复 `RELEASE` 只产生一次终结事件。

建议：

- 短回复完成后主动 `RELEASE`。
- 长时间 LLM / TTS / 动作流程中，在 processing deadline 接近过期前 `EXTEND_PROCESSING`。
- 默认初始处理窗口是 10 秒；续期后的绝对截止时间不能超过 session 创建后 180 秒，重复续期不会无限延长。
- 收到中断语义时及时 `INTERRUPT_ACK` 或释放。
- 模块停用、实体消失、玩家离线或世界切换时释放或注销 participant。

## 9. 监听状态事件

其他模块可以订阅：

```text
IaTopics.DIALOGUE_SESSION_EVENTS
PayloadType.of("DIALOGUE_SESSION_EVENT")
```

事件只包含 session 状态，不包含玩家正文、prompt、LLM response 或完整上下文。所有 RELEASED、EXPIRED、REJECTED 等终态都会在对应原因事件后发布一次 `CONVERSATION_SESSION_FINISHED`，订阅方可以统一用它结束 UI 或本地追踪状态。

状态事件适合用于：

- UI 显示当前对话 owner。
- 调试面板观察 session 生命周期。
- 非 owner 模块感知当前是否有人接管对话。
- 音频、字幕、视觉反馈模块做非正文状态提示。

状态事件不能作为获取对话正文的通道。

如果 UI 只需要展示“玩家此刻说话会被谁承接”，可以订阅映迹的伙伴广播：

```text
PresenceTopics.PARTNER
PresencePayloadTypes.PARTNER
```

该 topic 的载荷是映迹自己的 `PresencePartnerPayload`（不归对话契约），发布 `(playerId, moduleId, participantId, icon, defaultOwner, holdUntilMillis, holdDurationMillis, updatedAtMillis)`，不包含正文、prompt、上下文细节或仲裁原因：

- `icon` 是参与者注册时提供的伙伴标记贴图；
- `defaultOwner` 表示当前轮到默认承接者；映迹只按图标决定画不画——有图标就画（第三方被选成默认承接者时可见），没图标的（天枢）由主图标表达；
- `holdUntilMillis > 0` 表示此人正处在中标租期内，`holdDurationMillis` 是它的档位时长，倒计时环按这两者换算；
- `holdUntilMillis = 0` 表示这是预中标（上下文命中但还没中标），没有租期，也不画环。

IA 只在显示状态变化时发布：预中标人变化、中标（含续租）、租期到期回默认；没有固定刷新周期。

### 9.1 中断请求

用户短按语音键时，IA 会广播一条中断请求：

```text
IaTopics.DIALOGUE_INTERRUPT_REQUESTED
PayloadType.of("DIALOGUE_INTERRUPT_REQUESTED")
DialogueInterruptRequestedPayload(playerId, targetModuleId, targetParticipantId, occurredAtMillis)
```

- 它是请求，不是状态：IA 不释放会话、不调用任何模块的 cancel；
- `target` 是 IA 用和伙伴广播相同的当前目标计算重新裁定的（上下文 claim > 未过期租期 > 默认承接者），与是否存在活跃 session 无关；没有可点名目标时不会广播；
- 只有 `addresses(moduleId, participantId)` 为真的接收方应响应，其他模块忽略；
- 被点名的 owner 自行决定停 LLM/TTS/动作，并按 §8 自行 release；不响应时会话仍按 processing deadline 过期。

## 10. 参与仲裁的推荐流程

### 10.1 模块启动

```text
1. 注册自己的 delivery capability。
2. 构造 DialogueParticipantDescriptor。
3. 通过 DIALOGUE_PARTICIPANT_REGISTER capability 注册 participant。
```

### 10.2 收到 IA delivery

```text
1. 校验 DialogueDeliveryPayload。
2. 读取 repairedText / normalizedText。
3. 构造业务响应。
4. 如需 LLM，提交携带本轮 `messages` 的 LLMPromptRequestPayload。
5. 等待 LLM result 或 stream chunk。
6. 输出结果或执行动作。
7. 主动释放 session。
```

### 10.3 模块停止

```text
1. 取消本模块未完成任务。
2. 释放或取消当前持有的 session。
3. 注销 participant。
4. 清理本地 pending 请求。
```

### 10.4 退出世界后再次进入

IA 的 participant、owner、session、租期和伙伴广播的去重状态都属于当前世界会话内存状态，不跨世界保留。Core 在退出世界时销毁当前 IA 实例，再次进入世界时装配新的实例。IA stop 会先关闭当前 runtime generation 并取消 pending 到期任务与 Presence 请求，因此旧世界响应不能在新世界继续仲裁或投递正文。

因此外部模组必须把 participant 注册视为世界会话启动步骤：

```text
退出世界
  ↓
取消本模块 pending 请求并释放/注销当前会话资源
  ↓
再次进入世界，等待天枢模块会话启动
  ↓
重新注册 delivery capability 对应的 participant
```

不要缓存旧 `sessionId`、旧伙伴广播或“已经注册”的本地标记并跨世界复用。重新注册仍使用原有 `DIALOGUE_PARTICIPANT_REGISTER` 契约，不存在额外的恢复接口或兼容入口。

## 11. 不允许的接入方式

外部模组不得：

- 直接监听 ASR 文本来接管开放对话。
- 绕过 IR 直接向 IA 塞未经修复和结构化的正文。
- 通过公共 session event 获取正文。
- 自行广播玩家输入正文、LLM prompt 或 LLM response。
- 在非 owner 状态下处理当前 session 正文。
- 绕过 IA delivery，把非 owner 模块的内容伪装成当前对话响应。
- 把当前玩家对话交给后台任务承接（`LLM.REQUEST` 没有“对话/后台”分类，归属由 IA 的 owner 决定）。
- 自建全局线程池绕过协议中心调度。
- 长时间持有 session 不延长处理期限也不释放。
- 在模块卸载后保留 participant 注册。

## 12. 最小接入检查表

接入前确认：

- [ ] 有稳定 `moduleId`。
- [ ] 有稳定 `participantId`。
- [ ] 注册了接收 `DIALOGUE_DELIVERY` 的 capability。
- [ ] 提供了伙伴标记用的 `icon`（`.RULES` 必须；想被选成默认承接者就提供），并声明了 `holdTier`。
- [ ] 想出现在听澜的"默认承接者"候选里，`claimProfile` 用 `DEFAULT_OWNER`（可选再声明 `factoryDefaultOwner`）。
- [ ] `DialogueParticipantDescriptor.routeCapability` 指向该 capability。
- [ ] `routeCapability` 对应能力已经注册，且接收 `DialogueDeliveryPayload` 和 `COMMAND`。
- [ ] 能在模块停止时注销 participant。
- [ ] 能处理 `DialogueDeliveryPayload.expireAtMillis`。
- [ ] 对话型 LLM 请求使用 `LLMPromptRequestPayload`，正文组织进 `messages`。
- [ ] 需要 RAG 时先调 `LLM.CACHE_MANAGE`，自己把命中条目拼进消息。
- [ ] 不把 IA owner 判定或处理期限塞进 LLM payload；后台请求自己管期限与取消。
- [ ] 不直接访问 JavaLlamaServer HTTP，不直接订阅或广播底层 LLM 文本。
- [ ] 理解 `LLM_REQUEST` 的最终输出通过 result/chunk 协议响应返回。
- [ ] 完成后会释放 session，长任务会延长当前轮处理期限。
- [ ] 不把正文写入公共 topic 或普通日志；只有 Debug 构建中用户开启全局 Debug 后，正文才允许进入宿主集中管理的异步诊断落盘链路。

## 13. 示例身份对齐

假设某女仆模组注册：

```text
moduleId = module.maid
participantId = maid.default
routeCapability = MAID.DIALOGUE_INPUT
```

当 IA 选中该 participant 后，session owner 为：

```text
ownerModuleId = module.maid
ownerParticipantId = maid.default
```

女仆模组向 LLM 发对话型请求时使用：

```text
"LLM.REQUEST"
PayloadType.of("LLM_PROMPT_REQUEST")
LLMPromptRequestPayload（携带 messages；没有 lane 字段）
```

请求的消息与 RAG 内容由女仆模组根据 `DialogueDeliveryPayload` 构造。IA 不把 owner 或处理期限作为 LLM payload 字段传入；owner 事实保存在 IA session 中，并体现在只有当前 owner 才会收到正文 delivery。

女仆模组处理完成后，应通过 IA session control 释放，长任务才需要延长当前轮处理期限：

```text
sessionId = delivery.sessionId
turnId = delivery.turnId
```

只有当前 owner 能接收本轮 `DialogueDeliveryPayload`。非 owner 不应持有正文，也不应构造本轮对话的 LLM 请求。

## 14. 接入原则总结

1. 外部模组通过 participant 参与仲裁，不直接抢夺语音链路。
2. IA 决定 owner，owner 才能接收正文。
3. LLM 是 owner 可调用的能力，不是 owner 判定者。
4. 对话型 LLM 请求使用 `LLM_REQUEST + LLMPromptRequestPayload + messages`。
5. 后台 LLM 请求使用同一个能力入口，期限与取消由调用方自己管理。
6. 外部模组不要向 LLM payload 携带自声明 owner 或处理期限。
7. 非 owner 只能看状态事件，不能看正文。
8. LLM 输出必须绑定原始请求返回，不做底层 LLM 公共广播。
9. 所有跨模块公开通信走协议中心 capability 或 topic，请求结果走协议响应处理器。
10. 模组必须处理注销、释放、处理期限延长和超时。
## 诊断记录

IA 的仲裁与会话诊断由设置页右下角的全局 Debug 开关统一控制。开启后允许记录调试所需的对话载荷；关闭时不写入集中诊断文件。外部模组仍只能通过协议中心交互，不能直接访问诊断写入器。
