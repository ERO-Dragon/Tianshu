# 映迹：游戏内反馈与交互上下文模块设计

> 本目录的模块设计描述结构、意图和权衡；活动状态、payload 字段和发布规则以《Presence_产品活动协议使用文档》与代码为准。

## 快速摘要

1. **功能**：映迹为游戏提供当前环境信息，并为一个状态机控制的 shader 提供稳定产品状态。
2. **上下文**：IA、IR、AX 等模块通过协议中心按需请求玩家、世界、背包、效果和交互信息；返回内容只对应当前世界。
3. **产品状态**：主状态包含加载、空闲、聆听、思考、回复、错误、重连；`PROCESSING_TASK` 是唯一并行标记。HUD 不展示模块名、任务编号、错误细节或模型内部阶段。
4. **世界边界**：退出世界时清空上下文、状态和排队查询；重新进入后重新建立当前世界的数据。
5. **伙伴回复气泡（设计）**：任意伙伴可显式投递给玩家的回复，在屏幕右侧按轮展示。显示与设施面板设计见 §5.5。

## 1. 模块命名

中文名：

```text
映迹
```

英文/代码名：

```text
Presence
```

完整说明名：

```text
映迹：游戏内反馈与交互上下文模块
```

模块 ID：

```text
module.presence
```

## 2. 模块定位

映迹是独立的 universal 功能模组 `tianshu-presence`（客户端，零平台代码）；基座只负责在 api 端口
（`HudSurface` / `HudHost` / `ClientGameContextPort`）后面提供 Minecraft 落笔与 GUI 门控。映迹负责：

- 通过外层 platform 端口读取客户端状态
- 维护不可变快照
- 输出轻量 HUD 显示状态
- 通过协议中心暴露交互上下文查询能力
- 广播低频世界事件
- 发布映迹自己拥有的低频客户端 topic

实际 Minecraft GUI 绘制放在 `tianshu-neoforge` 的 `ui/hud`，不放进映迹采集和协议链路。

一句话定位：

```text
映迹负责游戏内状态反馈展示，并把 NeoForge 客户端交互状态快照化后接入协议中心。
```

## 3. 三期规划

### 3.1 一期：模块骨架与基础反馈

一期解决“能看见、能订阅、能查询”。

已确定范围：

- 轻量 HUD 状态展示
- 交互上下文快照
- Presence topic 发布
- Presence capability 查询
- 世界事件广播

一期不做：

- 大型 GUI 框架
- 复杂输入拦截
- 聊天历史
- 消息历史
- 通用世界扫描器

### 3.2 二期：字段收敛与链路收口

二期解决“快照怎么更新、谁来请求什么、字段怎么分组”。

已确定目标：

- 把 Presence 从“能拿到一堆字段”收口成“按字段组按需拿字段”
- 让需要的模块通过 `PRESENCE.QUERY_CONTEXT` 请求（后来听澜改为订阅 §5.2 交互摘要）
- 让映迹只读取本次明确请求的字段组
- 让快照结构稳定，不再依赖同步桥

已完成：

- `PRESENCE.QUERY_CONTEXT` capability 已接通
- `PRESENCE.WORLD_EVENT` 已收敛（聊天作为事件类型并入，见文末修订）
- 旧的同步上下文桥已移除
- AX 走 Presence 请求链路；IA 改为订阅 §5.2 交互摘要并用它仲裁；IR 不查询（见 §7）
- 空 fact 请求不再隐式返回默认上下文

当前规则：

- 除变化驱动的轻量交互摘要外，其他字段组都在请求被回答的那一刻采集，没有“事件保温”路径。
- 玩家状态、背包、装备、药水效果和世界环境等动态事实每次请求都重新读取当前世界。
- 同一 client tick 中的多个请求共享一次平台快照，避免重复读取 Minecraft 对象。
- 采集抛异常时只让这一批请求失败，不能把异常抛进客户端 tick。

二期原则：

- 不做固定保鲜扫描
- 不做 interest 体系
- 没有查询请求时不读取动态事实组；轻量交互摘要仍按 client tick 比较已有状态，只在变化时发布
- 查询快照失效只影响后续按需读取；交互摘要由独立 watcher 维护，不触发背包或附近世界扫描
- 请求方必须显式传 `requestedFactIds`

动态事实按请求捕获，没有 dirty 标记：没人请求就不读，请求一次读一次。轻量交互摘要是例外，它只读取当前交互状态并按变化发布。

当前字段组：

```text
INTERACTION_CONTEXT
PLAYER_INVENTORY
PLAYER_EQUIPMENT
PLAYER_ACTIVE_EFFECTS
PLAYER_STATUS
WORLD_ENVIRONMENT
```

### 3.2.5 二点五期：平台端口解耦

二点五期解决“映迹核心不直接绑定 NeoForge / Minecraft 版本 API”。

已确定目标：

- 映迹采集链只依赖 `ClientGameContextPort`
- 映迹文本映射只依赖 `PresenceTextProvider`
- NeoForge / Minecraft 的活对象读取、screen 分类、成就包解析、注册表读取、本地化 API 都放在外层 adapter 和 event 包
- 映迹事件入口尽量接收普通值或平台端口，不让 `Screen`、`Component`、packet 等版本敏感类型流入映迹核心

已完成：

- `PresenceEventCollector` 不再直接读取 `Minecraft.getInstance()`
- `PresenceEventCollector` 不再接收 `Screen`、`Component`、`ClientboundUpdateAdvancementsPacket`
- `PresenceContextFactMapper` 不再直接调用 Minecraft `I18n`
- NeoForge 细节集中到 `NeoForgeGameContextPort`、`NeoForgeWorldEventHooks`、`NeoForgeAdvancementEventTracker`、`NeoForgePresenceScreenClassifier`、`NeoForgeHudHost` / `NeoForgeHudSurface`

### 3.3 三期：UI 解耦与能力扩展

三期解决“映迹怎么继续长，但不把自己长成怪物”。

三期目标：

- 把 HUD 渲染进一步从采集链路里拆开
- 把游戏内 HUD 绘制放到 `tianshu-neoforge` 的 `ui/hud`
- 让映迹核心只输出纯显示状态，不直接碰底层 GUI API
- 设置页只控制 HUD 总开关和可选显示元素，不改变产品活动的来源或语义
- HUD 元素允许逐步扩展成文本、icon、shader 等多种绘制形态，但只能停留在 GUI 层
- 给未来调试页预留 GUI 层入口，但不回流到协议 adapter
- 让 Presence 继续保持“轻量上下文模块”，而不是全局运行时

已完成：

- `PresenceHudDisplay` 作为 HUD 纯显示数据
- `PresenceClientRuntime.currentHudDisplay()` 输出当前 HUD 状态
- `PresenceHudLayer`（映迹侧）负责 HUD 元素调度，并通过 api 的 `HudSurface` 绘制；平台侧
  `NeoForgeHudHost` 只负责图层注册、两套时钟、GUI 门控、异常熔断，`NeoForgeHudSurface` 只负责落笔
- `PresenceHudElementFrame` 承载元素类型、状态、显示数据、两套时钟和状态时间
- `PresenceActivityTracker` 聚合显式 `PRESENCE.ACTIVITY`，并输出主状态（聆听是其中之一）与后台标记
- `PresenceHudSettings` 控制 HUD 总开关、图标、尺寸、视觉预设和位置（持久化在
  `presence.properties`，不再进 `ClientConfig`）
- Presence 图标在映迹侧按渲染帧采样，使用单调时间驱动 shader；shader 程序不可用时图标不绘制，
  没有 Java 回退层。loading 与预设通过中心实心点交接：loading 先收成点，所选款式再从点展开，同一时刻只画一个程序。
  渲染帧消费的是 Presence client 已缓存的
  不可变展示快照，不在每帧扫描活动表或重新计算状态。
- 映迹设置页已接入设置控制台，不再暴露按 ASR / LLM / TTS / AX 过滤产品活动的旧选项
- 内测调试开关已接入设置页，默认关闭
- 模块流水线调试视图只读读取 `ModuleStatusCache`，不订阅新 topic，不保存历史
- AX 在 IA delivery 建立有效回合后显式发布 `THINKING`，首次可见输出后切换为 `RESPONDING`

后续方向：

可能方向：

- 更细的状态展示样式
- 新的低频 Presence topic
- 新模块接入统一查询

三期不做：

- 不把映迹改成完整 GUI 框架
- 不把 Presence 改成业务调度中心
- 不把状态展示改成消息历史系统
- 调试流水线不常开，必须由内测/上线开关控制

## 4. 当前实现边界

映迹只做这些：

- 通过 platform 端口采集客户端状态
- 在请求被回答时按字段组采集，同一 tick 合并成一次平台抓取
- 聚合 `PRESENCE.ACTIVITY` 并输出 `PresenceActivitySnapshot`
- 处理 `PRESENCE.QUERY_CONTEXT`
- 发布 `PRESENCE.WORLD_EVENT`（聊天是其中的 `chat_message` 事件类型）
- 输出本地 HUD 显示状态

映迹不做这些：

- 不替 AX 编排 prompt
- 不替 IA 做 owner 仲裁
- 不替 IR 做文本修复
- 不改协议中心功能定义
- 不在 common 引入 NeoForge 活对象
- 不在采集、查询、状态映射链路里直接依赖 NeoForge / Minecraft 版本 API
- 不直接执行 Minecraft HUD 绘制
- 不决定 GUI 元素的具体绘制形态

## 5. 协议入口

### 5.1 Capability

```text
PRESENCE.QUERY_CONTEXT
```

用途：

- AX（以及任何需要完整快照的消费者）按需通过 `PRESENCE.QUERY_CONTEXT` 请求当前客户端上下文；听澜的仲裁不查，改用 §5.2 的交互摘要
- 请求方通过 `requestedFactIds` 指定需要的事实
- 映迹返回 `PresenceContextSnapshotPayload`
- 需要时由下一次 client tick 捕获或刷新

### 5.2 Topic

```text
PRESENCE.WORLD_EVENT
```

`PRESENCE.WORLD_EVENT` 是映迹自己的世界事实通道，**一条 payload 描述一个 kind 在 1 秒窗口里的全部发生**：

- `occurrences` 是分组列表：相同 `values` 发生 N 次合成一组 `Occurrence(N, values)`；一秒内 20 个泥土 + 60 个石头是同一条 payload 的两组；
- `values()` 返回第一组、`totalCount()` 返回总次数——旧代码按单条事实读也能跑，只是看到第一组；
- 每种 kind 每秒最多一条 payload；每 kind 每窗口最多 32 组不同值，超出部分计数并写一条 `presence.world_event_capped` 诊断（只记 kind 与条数）；
- 发布在 `PresenceClientRuntime.tick()` 里结算，窗口满 1 秒才发；换世界直接丢弃未结算窗口，不带进新世界。

聊天不再有独立 topic：它是 `chat_message` 这个 kind（见文末修订）。

```text
PRESENCE.INTERACTION_CONTEXT
```

`PRESENCE.INTERACTION_CONTEXT` 是"玩家此刻在跟什么交互"的摘要，供思衡维护预中标人（§5.4）：

- 只含仲裁条件能读到的上下文：准星命中与目标实体（ref id + 类型 id + 显示名 + 距离）、主手与装备物品 id（主手带显示名、维度带显示名，供 delivery 措辞）、潜行、交互键、屏幕类型、维度；
- 在 `PresenceClientRuntime.tick()` 里比较这些值，**变了才发**，topic 用 `LATEST_ONLY`；显示名与距离不参与"变了"的比较——世界换语言或玩家走近一格都不是新交互。因此措辞里的距离最多旧到上一次交互变化，这是刻意取舍：距离只用于措辞，不值得为它增加推送；
- 读的都是现成数据（`hitResult`、主手栈、当前 Screen）：不额外做 raycast、不扫背包、不带 NBT；
- **它既是预中标人的输入，也是仲裁与 delivery 的输入**：听澜开口时冻结最近一次推送，不再另发 `PRESENCE.QUERY_CONTEXT`，因此画面上的预中标人与这一轮的承接者吃的是同一帧；`PRESENCE.QUERY_CONTEXT` 仍保留给需要完整快照的消费者（如天枢的动态事实）；
- 思衡只跑客户端（双端化方案：听澜 / 回响 / 织言 / 天枢四个特性 jar 只装客户端，服务端只装内核且不装配模块），所以这份摘要按"本机玩家"维护一个槽位就够，不需要按 `playerId` 分槽；
- 摘要是 claim 条件能读到的全部字段——契约里没有、摘要里也不会有的东西不再留位置。原先的四条条件（`NEAREST_ENTITY_WITHIN`、`INTERACTION_TAG`、`CROSSHAIR_HIT`、`CONTEXT_FACT`）已因缺少产出者或与 `CROSSHAIR_ENTITY` 空参重复而从契约删除。

### 5.3 产品状态图标

映迹对外只提供一套产品状态，不为每个模块分别建立 HUD 状态。状态来自模块显式发布的 `PRESENCE.ACTIVITY`，不会从 `MODULE_STATUS`、模块自己的状态 topic 或 `TTS.PLAYBACK` 推断。

主状态（互斥，只有一个）：

- `IDLE`：当前没有仍然有效的主活动。
- `LISTENING` 从开始录音持续到仲裁方收到文本修复结果。HUD 在此期间显示聆听状态。
- `LOADING`：模型或服务正在真实加载、预热，暂时还不能提供对应能力。
- `THINKING` 从伙伴接单并开始准备回复时开始，持续到首段可见输出之前。
- `RESPONDING` 表示伙伴正在展示或播报本轮回复。
- `RECONNECTING`：某条能力通道启动失败后正在退避重连，恢复后自动结束。
- `ERROR`：某条能力已确定不可用，需要玩家处理（配置、凭据、模型文件）。

并行标记（可以与任意主状态同时存在）：

- `PROCESSING_TASK`：后台任务正在跑，包括 AX 记忆维护；只是"还在忙"的标记，不参与排序。

每种活动类型的所有者与显示规则声明在 `PresenceActivityType` 上。聆听由 `module.asr` 开始，允许解析这一轮的模块结束。思考、回复、错误、重连、加载与后台任务均允许各模块发布和结束自己的活动。

主状态优先级为：

```text
LISTENING > RESPONDING > THINKING > ERROR > RECONNECTING > LOADING > IDLE
```

排序按玩家注意力：前台对话（含聆听）永远在上；没有对话在跑时，失败压过自恢复的重连与加载；后台任务不参与排序。失败不打断正在进行的对话——模块出错时先结束自己的阶段活动。

`LISTENING` 从录音开始，覆盖识别和文本修复。正常路径上，思衡收到修复结果后结束聆听，再仲裁并投递。伙伴接单后发布思考。如果 HUD 在两个事件之间取样，会暂时显示当时有效的主状态，无其他活动时为空闲。

`PROCESSING_TASK` 是唯一并行标记：HUD 在主状态旁边画一个后台工作小点，不创建组合枚举，也不改变主状态；`LISTENING` 则是主状态本身，图标进入聆听脉冲。`DEGRADED` 已删除——它是性能细节，不是玩家能感知的产品状态。

两种运行时状况只表达"这条能力现在能不能用"：`RECONNECTING` 在通道恢复或模块停止时显式撤回，`ERROR` 在失败时发布、恢复时撤回，TTL 只是进程崩溃时的兜底。错误码、堆栈、队列长度、细分加载阶段和下载进度仍不进入产品状态；需要调试时只在设置页调试区域、诊断或日志查看。未来 shader 只消费 `primaryState`、`backgroundTask` 和状态持续时间，视觉参数不进入协议 payload。

#### 5.3.1 主状态的视觉语言

三款共用一套产品状态。游戏和浏览器预览都从映迹的语言分片读取款式名。

| 款式 | 配置值 | 视觉表现 |
|---|---|---|
| 千相 | `PRESET_THREE` | 距离场轮廓连续变形。思考时双环绕核转动，回复时五条短柱依次起伏。 |
| 琉光（默认） | `PRESET_FOUR` | 透明球壳内，空闲时内核近乎静止，聆听时泡膜起伏，思考时光沿极光幕向两侧展开，回复时暖色光纹横向流动。 |
| 弦歌 | `PRESET_FIVE` | 三条彩带舒展、交织或传递波峰。错误时光带变红并错开，重连时中央间隙周期变化。 |

每款使用一个片元程序。空闲、聆听、思考、回复、错误和重连之间按状态权重在 480 ms 内形变。加载通过 `Morph` 在当前形态、中心点和六点液体簇之间交接，用时 900 ms。旧配置和预览链接中的 `PRESET_ONE` 对应琉光，`PRESET_TWO` 对应弦歌。

### 5.4 对话伙伴标记：预中标人与中标人

映迹在主图标上显示"你现在在和谁说话"。这是**并行展示信息**，不参与主状态。这里有两个不同的东西，混在一起会让倒计时语义出错：

| | 怎么产生 | 租期 | 什么时候变 |
|---|---|---|---|
| **预中标人** | 上下文命中：准星指着谁、主手拿着什么、身穿什么、交互键与潜行 | 没有，不倒数也不续租 | 上下文一变就变 |
| **中标人** | 某一轮真正仲裁给了谁（含醒词、句子里点名的对象） | 有，按注册档位开租期，每轮再中标则续租 | 每轮仲裁出结果、租期到期 |

- 预中标人回答"如果现在开口会归谁"，与 ASR 无关：不说话、不按键，指针一移它就变。
- **醒词与"句子里点到了某个对象"不制造预中标**：它们是你开口之后才有的证据，只能在那一轮仲裁里赢下中标。预中标算的是"你还没说话"，没有文本可比，所以只有上下文类条件参与。
- 中标人才决定"接下来这段时间没有硬 claim 的话归谁"；租期是标记上唯一会倒数的时间。
- 中标决定伙伴身份。接下本轮的模块（包括第三方）可以通过 `PRESENCE.ACTIVITY` 发布自己的思考和回复，详见[产品活动协议](Presence_产品活动协议使用文档.md)。只有伙伴广播时，主球继续显示当前有效的主状态。

#### 5.4.1 仲裁规则（思衡负责，映迹只消费结果）

1. **硬 claim 优先，且上下文高于醒词**：指着某个会 claim 的实体说话，一定归它，即使句子里点了别的模块的名字——被指着的人有预约，醒词没有。
2. **没有硬 claim**：上一个中标人的租期未过期 → 仍然归它，租期从这一轮重新计时。
3. **租期已过期或从来没人中标** → 回归**默认承接者**。默认承接者可以在听澜设置里选：候选是注册时声明了 `DEFAULT_OWNER` 的参与者（天枢就是其中之一，并声明自己是"出厂默认"），也可以选"无"——选"无"时这一轮直接拒绝（`NO_OWNER`），不再兜底。没配置过时用出厂默认（天枢）；没装天枢则为无。

- 档位只有四档：`20s` / `10s` / `5s` / `0s`，模块注册时声明；天枢用 `10s`，`0s` 表示不持有（每轮都必须靠硬 claim）。
- 硬 claim 换人时，原中标人的租期**立即作废**；新中标人的租期从这一轮开始算。
- 硬 claim 用"说话开始时冻结的上下文"计算：即使还没有文本，也能命中上下文类 claim（准星实体、手持物、屏幕状态等）。这份冻结帧就是 §5.2 摘要的最近一次推送，不现抓。
- 租期只属于中标人：预中标人没有租期，指针移开就没了，不存在"倒数到一半"的预中标。
- 聆听期间屏幕上显示的就是预中标人——它在开口之前就已经在了，和之后的真实仲裁用的是同一份上下文，不会出现"预览说酒狐、结果给天枢"。

#### 5.4.2 契约：`PRESENCE.PARTNER`

这条广播归映迹所有，和 `PRESENCE.ACTIVITY` 同一套办法：主题 `PRESENCE.PARTNER`、载荷 `PresencePartnerPayload` 都由映迹定义，类放在 `tianshu-presence` 的 `function.presence.payload` 区，与 `PresenceActivityPayload`、`PresenceContextSnapshotPayload` 并列。写入方是算得出这个结果的模块（当前只有听澜），映迹订阅并渲染；主题用 `LATEST_ONLY`，只在变化时发布。

| 字段 | 语义 |
|---|---|
| `playerId` | 伙伴归属的玩家 |
| `moduleId` / `participantId` | 当前预中标/中标者的身份，用于诊断和活动归属 |
| `icon` | 参与者注册时必须提供的贴图路径（`namespace:textures/...`），映迹只渲染合法 `ResourceLocation`；没有图标的参与者（天枢）由主图标表达 |
| `defaultOwner` | 是否为默认承接者。默认承接者**有图标就画**（第三方当默认承接者时可见），没图标的（天枢）由主图标表达 |
| `holdUntilMillis` | 中标租期的截止时间；`0` 表示没有租期（预中标，或 `0s` 档） |
| `holdDurationMillis` | 该参与者的档位时长，倒计时环据此换算进度；预中标时为 `0` |
| `updatedAtMillis` | 这次广播的生成时间 |

- **不包含显示名**：HUD 不显示任何文字，伙伴身份只靠图标/效果表达；显示名仍留在参与者描述里供思衡诊断使用。
- 发布时机只有三种：**预中标人变化**、**中标（含续租）**、**租期到期回默认**；另外参与者注销、模块停止、世界退出时清空。没有固定刷新周期，没有事件就没有流量。
- 去重按"显示状态"比较，键里必须包含 `holdUntilMillis`：同一个人续租时截止时间变了，不重发一次环就不会重走。
- 世界退出后清空；没有承接者时写一条空广播，映迹隐藏标记。

#### 5.4.3 渲染

- 伙伴贴图在主图标左上角的徽标内轻轻摇摆。徽标出现时主图标移向右下并缩至原尺寸的 88%，徽标收起后恢复居中。空闲、聆听、思考和回复允许显示徽标；加载、错误、重连立即隐藏徽标和环。
- **换人**：**整套标记（图标 + 环）一起交叉溶解**——旧的一份淡出、新的一份淡入，两者共用同一个 alpha，不做旋转、不做缩放、也不做位移。只有"从无到有"和"从有到无"才播旋转/缩放；换人只是换主题，不值得入场动画。
- 新获租时，环从零向实时余量增长。续租时从已显示的长度向新截止时间对应的余量增长，动画用时 220 ms。原租约被预中标临时遮住后再次出现时，直接显示原截止时间对应的余量。
- **离场**：中间图标**旋转 + 缩小 + 淡出**（320ms），环随之缩退。入场与离场互为镜像：同样 320ms、同样 180° 与 55%↔100% 的幅度，方向相反。

下表列出可显示伙伴徽标时的常见切换。

| 从 → 到 | 触发 | 动画 |
|---|---|---|
| 无 → 预中标 | 上下文命中：指着 / 拿着 / 潜行，思衡判定有人满足预中标条件 | 图标旋转放大淡入 320ms（180°、55%→100%），无环 |
| 无 → 中标 | 首次获得有效租约 | 图标入场，环从零向实时余量增长 |
| 任何伙伴 → 另一伙伴 | 预中标变化或实际换人 | 两枚徽标交叉淡化 260 ms，各自的环随徽标淡化 |
| 同一伙伴 → 中标或续租 | 收到本轮的新租约 | 图标保持原位，环从已显示的长度向新余量增长 |
| 预中标 → 已见过的租约 | 准星移开，恢复之前的中标人 | 按原截止时间显示环 |
| 伙伴 → 无 | 普通状态下失去可见图标 | 徽标与环旋转、缩小、淡出，历时 320 ms |

环沿徽标边缘绘制，进度等于剩余租期除以档位时长。预中标和无租约的默认伙伴仅显示图标；正在显示的伙伴恰好持有租约时才显示环。默认伙伴可常驻。仲裁停止更新时，带截止时间的标记在到期 1 秒后由映迹兜底清除。

- 贴图缺失（资源包没有该路径）只记一条诊断并跳过图标，不显示破图，也不阻塞主状态。

#### 5.4.4 边界

- 伙伴标记不改变主状态，不参与主状态排序，也不产生组合枚举。
- 每帧只读不可变快照；图标、环、摇摆都是本地渲染，不产生协议流量。租期截止时间用墙上时钟比较（和思衡写入时同源），动画相位用渲染时钟，所以环不会和图标消失时刻错开。
- 租期到期不轮询：有活跃租期时排一个到期任务，续租即取消重排；到期触发一次重算，若当时画面已被预中标人占着则结果不变，靠"显示状态"去重不会发包。

### 5.5 对话气泡

天枢可为一轮对话选择要显示的玩家发言和伙伴回复，两类消息都进入右侧半透明气泡。每条消息自己的角色身份、图标和正文由发布方决定，玩家发言与伙伴回复可分别显示或省略。角色名和图标锚定在各自气泡右下侧，流式正文从固定边界增长，不推动署名位置。思考期间只有现有状态图标。准星改变、租约到期或另一伙伴中标都不改变已有消息的署名。没有头像时仍保留角色名与正文。

#### 5.5.1 阅读与布局

- 显示区域默认在右侧、中线偏下，消息右边缘保持固定并向上容纳消息，给准星、快捷栏和字幕留出空间。角色标识右对齐，正文区保持稳定的左边界。游戏接入时结合原版计分板与字幕的实际占位测试窄屏。没有消息时立即释放绘制区域。
- 按消息首次到达的顺序排列，新消息在下方。玩家发言与伙伴回复都由天枢按轮独立选择发布，正文可来自玩家语音转写或伙伴输出。区域能放下多少个完整气泡就显示多少个。高度不足时优先显示最近的消息；暂时隐藏的消息仍可接收增量，腾出空间后按原顺序恢复，直至撤回或到期。一次投递的玩家短句按内容收窄。流式回复自首段起使用完整区域宽度，按实际字体度量换行，尊重显式换行。单条超过可用高度时显示最新的完整行。
- 气泡底板半透明。收到首段或整句时，正文、署名和底板一起从下方轻轻上滑并淡入，200 毫秒后就位。流式追加沿用首次入场时间。收齐正文后开始计算阅读时间，随后在原位用 320 毫秒淡出。明确取消立即撤回，断流且缺少终态的回复按无更新超时清理。

#### 5.5.2 设施面板

在「映迹 → 伙伴回复」提供以下设置。下列数值是首轮调参起点，宽高按 GUI 逻辑视口计算。更改 GUI 比例、窗口尺寸或语言后重新排版。

| 设置 | 初始值 | 调整范围与含义 |
|---|---|---|
| 显示对话气泡 | 开 | 受 HUD 总开关控制，独立于动态图标开关。关闭后清空当前展示，重新开启从下一轮开始。 |
| 显示区域宽度 / 高度 | 30% / 28% | 宽 18–45%，高 15–45%。约束整组消息占屏的范围。 |
| 气泡大小 | 100% | 75–150%。调整头像、边距、内边距和圆角，文字仍受区域边界约束。 |
| 字体大小 | 100% | 75–175%。相对游戏字体调整正文和署名，按新字号重新换行。 |
| 底板不透明度 | 65% | 0–100%。0% 仍可读正文，100% 为实心底板。 |
| 完成后停留时间 | 6 秒 | 2–30 秒，从该轮完成时计时。调整时以原完成时刻重算。 |

位置编辑器在游戏画面上叠加一层轻微暗色。拖动对话区域内部可平移，拖边调整对应的宽或高，拖角同时调整宽高。范围按屏幕百分比保存，变更仅影响排版。图标拖动内部可平移，拖边或角调整边长，始终保持正方形。编辑器保存到面板草稿，关闭或按 Esc 放弃这次拖动。

游戏设置复用映迹现有的草稿、保存与重置流程，持久化到 `presence.properties`。旧配置缺项或出现非有限数时采用默认值，越界数值限制到合法区间。面板标题、选项与单位进入映迹中英文语言分片。网页预览通过 HUD 导出的 replyBounds 使用同一组边界与默认值。

#### 5.5.3 协议与生命周期

- 映迹拥有独立的可选回复展示契约，第三方通过协议中心接入。正文单向进入展示层。`PRESENCE.ACTIVITY` 继续表达状态，`PRESENCE.PARTNER` 继续表达仲裁结果。展示正文不生成 `chat_message` 世界事件。
- 一条显示消息由发布方身份、稳定轮次 ID、消息角色与稳定消息 ID 联合标识，绑定当前世界会话。角色可为玩家或伙伴，署名、可选图标和具体展示正文由发布方选择。天枢可按轮发布语音转写、伙伴回复或两者，也可省略任一条。映迹不自行推断要展示哪一段。首版采用带单调序号的有序正文增量与最终完整正文。生产方合并高频 token 后再投递，终态立即提交最终正文。接收方可跳过中间片段，忽略重复、过期及终态后的更新。仅收到完成包也能显示完整消息。
- 天枢设施面板分别控制玩家发言气泡、伙伴回复气泡、完整回复写入原版聊天栏及朗读。两种气泡默认开启，聊天副本默认关闭。选中聊天副本后，天枢在完成时写入一次，即使映迹关闭也能读到回复。气泡使用单向主题，无须等待展示回执。由天枢冻结本轮两种气泡的选择。
- 外部模组用自己的来源 ID 构造 `PresenceReplyPublisher`。通过 `publish` 投递 `COMPLETE` 可一次展示整条消息。流式消息从 `stream(message)` 获取句柄，逐次 `append`，成功时 `complete(fullText)`，中断时 `close()`。同一条消息保持 Message 身份与创建时间稳定。
- 映迹在客户端按世界会话收取有界更新，限制每条正文长度与终态去重记录，通过到期和断流超时清理活动消息。正文以有序增量传送，不为每个 token 重发整篇累计文本。生产方把一帧/一 client tick 内生成的片段合并后再投递，避免 token 速率直接放大协议消息数。序号缺口不阻塞 HUD，终态携带最终正文并覆盖本地累积结果。单条正文上限 2048 字符，发布助手每个 client tick 最多提交一个增量批次；终态优先投递。超限正文在 Unicode 码点边界截断并显示完整性提示。退服、换世界或模块关闭时释放消息、排版缓存和订阅对应的会话资源，拒收旧会话的迟到包。
- 回复正文在客户端运行时组装为有界快照。网络投递只更新快照，不在协议回调中触碰 HUD 或 Minecraft 对象。HUD 每帧只绘制已算好的气泡；正文、字号、屏幕尺寸、GUI 比例或字体资源变化时才重新换行和测量。流式更新在下一次 HUD 帧前合并；同一帧无论收到多少包只排版一次。稳定行保留已测量宽度，只重排末行；显式换行或设置变化时才重排全文。时钟只驱动淡入淡出，不触发文字测量。
- 缓存只保留当前展示队列所需的行布局，并随消息退出或字体重载清理。复用不可变的已排版行和颜色值；按区域高度限制绘制行数，并限制单条文本长度，避免生成无界任务队列、逐 token 缓冲对象或每帧临时字符串。空闲时不创建计时任务，使用 HUD 帧传入的时间检查到期。

#### 5.5.4 绘制边界与舟楫接口

游戏内实现复用舟楫 API 的 `HudHost` 注册层，以及每帧提供的 `HudSurface`。映迹仍决定气泡布局、颜色、透明度、文本和绘制顺序；适配器通过包装好的 surface 调用平台绘制。不得在映迹里直接依赖 Minecraft GUI、字体、pose stack、渲染系统或 loader API，也不为气泡另建一套逐帧回调、字体缓存或渲染状态管理。

`HudSurface` 提供 GUI 逻辑尺寸和气泡底板绘制。舟楫 1.21.1 的 Fabric 和 NeoForge 均已提供 `ScalableTextSurface`。气泡布局器应按玩家选择的同一字号比例测量行宽、行高并绘制正文与署名。流式回复按帧合并更新，复用稳定行。文字测量修订号 `textMetricsRevision()` 改变时，当前可见回复须在下一帧重新换行，即使没有收到新文本。

#### 5.5.5 建设与验收顺序

1. 在现有 HUD 预览内调试短句、长回复流式换行、两位伙伴相继发言、显示范围和半透明底板。用窄屏、极限字号和浅色背景检查可读性。
2. 将舟楫的缩放文字接口接入映迹设置会话与气泡绘制元素。在两种加载器上核对保存、取消、重进游戏、GUI 比例变化和原版 HUD 避让。让一段长回复停在窄气泡内，切换字形更宽的资源包，确认已有文字重新换行。
3. 接通协议中心、天枢和 Lab 第三方发布者。覆盖无正文、仅完成包、重复与缺序号、长时间流式输出、插话取消、伙伴切换、断流、世界切换、纯语音与聊天回退。性能验收分别记录空闲、稳定文字显示、连续流式输出的帧时间和分配；统计每秒布局重算次数，并确认消息清场后会话、计时与缓存可回收。

## 6. 交互上下文

映迹维护的是轻量快照，不是完整客户端状态。

当前快照字段：

- `playerId`
- `dimensionId`
- `dimensionDisplayName`
- `screenKind`
- `heldItemId`
- `heldItemDisplayName`
- `equippedItemIds`
- `crosshairTarget`
- `interactionKeyDown`
- `attackKeyDown`
- `sneaking`
- `playerStatus`
- `worldEnvironment`
- `inventoryItems`
- `equipment`
- `activeEffects`
- `capturedAtMillis`

### 6.1 采集策略

| 策略 | 适用字段 | 说明 |
|---|---|---|
| 请求捕获 | 全部字段组 | 请求被回答的那一刻读取一次，没有保温或后台扫描 |
| 同 tick 合并 | 一次抓取的并集 | 同一 client tick 内排队的请求共享一次平台采集 |
| 变化推送 | 仅交互上下文摘要 | §5.2 的摘要：每 tick 比较摘要字段，变了才推；不参与查询快照 |
| 降级 | 任意字段组 | 采集抛异常时这一批请求失败（`PRESENCE_CAPTURE_FAILED`），不抛进客户端 tick |

变化推送不是保温：推的是一份独立的、只含仲裁条件所需字段的摘要，查询快照该现采还是现采，两者不共享缓存。

第一版明确不做：

- 不常态扫描完整背包
- 不做无白名单的常态附近扫描（claim 需要的最近实体沿用既有白名单低频扫描）
- 不做固定间隔保鲜
- 不做 request interest
- 不用按键 / 鼠标 / 屏幕事件保温查询快照（查询时现采；屏幕变化只驱动 §5.2 的预约摘要推送）

## 7. IA / IR 的关系

映迹不直接参与业务决策，只提供当前上下文。

IA / IR 的调用方式：

```text
业务模块
  -> 请求 PRESENCE.QUERY_CONTEXT
  -> 映迹下一次 client tick 采集并回答
 -> 返回不可变快照
 -> 业务模块继续处理

世界退出后，旧查询不会延迟到新世界继续完成；排队请求会以世界会话结束失败，业务模块应按自身生命周期处理该结果。
```

IA 与映迹有两条关系：

- 常态订阅 §5.2 的交互上下文摘要，维护预中标人（§5.4）——不说话、不按键，指针一动它就在更新；
- 玩家开始说话时，把最近一次摘要按 sessionId 冻结做本轮仲裁，不再现抓一次完整快照，所以仲裁没有上下文等待；
- 承接者自己需要的完整上下文按需自取（天枢已经在自己的回合里查 dynamic facts），不经过仲裁路径。

IR 不再查询映迹：命名物体增强改为在天枢侧自采（`AsrTextRepairer` 的注释说明了代价——代词不再解析到手持物，其余不变）。

## 8. 当前 NeoForge 结构

```text
tianshu-presence/src/main/java/.../function/presence/
  PresenceClientRuntime
  PresenceModule
  PresenceModuleInstaller
  PresenceProtocolAdapter
  PresenceTextProvider

tianshu-presence/src/main/java/.../function/presence/capture/
  PresenceEventCollector
  PresenceWorldEventSink

tianshu-presence/src/main/java/.../function/presence/context/
  PresenceContextFactMapper
  PresenceContextQueryCoordinator
  PresenceInteractionContextWatcher      §5.2 的摘要变化检测与推送
  PresenceContextResponder

tianshu-presence/src/main/java/.../function/presence/context/
  PresenceContextGroup

tianshu-presence/src/main/java/.../function/presence/model/
  PresenceActivitySnapshot
  PresenceContextSnapshot
  PresenceEquipment
  PresenceInventoryItem
  PresencePlayerStatus
  PresencePotionEffect
  PresenceScreenKind
  PresencePrimaryState
  PresenceTargetSnapshot
  PresenceWorldEnvironment

tianshu-presence/src/main/java/.../function/presence/payload/
  PresenceActivityAction
  PresenceActivityPayload
  PresenceActivityType
  PresenceContextQueryPayload
  PresenceContextSnapshotPayload
  PresenceInteractionContextPayload
  PresencePartnerPayload
  PresenceWorldEventPayload

tianshu-presence/src/main/java/.../function/presence/protocol/
  PresenceContextFactIds

tianshu-presence/src/main/java/.../function/presence/status/
  PresenceActivityTracker
  PresenceHudDisplay

tianshu-presence/src/main/java/.../function/presence/hud/
  PresenceHudSettings
  PresenceHudVisualPreset
  PresenceHudVisualState
  PresenceHudLayer
  ReplyArea
  PresenceHudElementFrame
  PresenceHudElementState
  PresenceHudElementStateTracker
  PresenceHudElementTiming
  PresenceHudElementUpdateContext
  PresenceHudLayout
  PresenceHudVisualParameters
  PresenceHudVisualTransition
  PresenceIconElementController
  PresenceIconElementRenderer
  PresencePartnerIconRenderer
  PresenceShapeWeights
  PresenceBadgeProgram

tianshu-presence/src/main/java/.../function/presence/
  PresenceModuleRegistration
  PresenceModuleProvider
  PresenceModuleConfig
  PresenceHudShaders

tianshu-presence/src/main/resources/assets/tianshu_presence/shaders/core/
  presence_preset_three.json / presence_preset_three.fsh  (千相)
  presence_preset_four.json / presence_preset_four.fsh    (琉光)
  presence_preset_five.json / presence_preset_five.fsh    (弦歌)
  presence_partner_badge.json / presence_partner_badge.fsh
  presence_icon.vsh

tianshu-api/src/main/java/.../api/client/host/hud/
  HudSurface
  HudLayer
  HudHost
  HudFrameContext
  HudProgram
  HudProgramId
  HudUniformSink
  HudShaderCatalog
  HudAnchorEditor
  HudAnchorView
  HudAnchorPoint

tianshu-api/src/main/java/.../api/client/host/game/
  ClientGameContextPort
  GameInteractionContext
  GameTarget
  GamePlayerStatus
  GameInventoryEntry
  GameEquipment
  GameEffect
  GameWorldEnvironment
  GameScreenKind

tianshu-api/src/main/java/.../protocol/payload/
  WorldEventPayload
  WorldEventTypes

tianshu-presence/src/main/java/.../function/presence/partner/
  PresencePartnerStore
  PresencePartnerSnapshot

tianshu-presence/src/main/java/.../function/presence/diagnostics/
  PresenceDebugPipelineSnapshot

tianshu-presence/src/main/java/.../function/presence/settings/
  PresenceSettingsRegistrySource
  PresenceSettingsAccess

tianshu-adapter/1.21.1-neoforge/src/main/java/.../neoforge/ui/hud/
  NeoForgeHudHost
  NeoForgeHudSurface
  HudShaderPrograms
  HudAnchorEditorScreen

tianshu-adapter/1.21.1-neoforge/src/main/java/.../neoforge/adapter/
  NeoForgeGameContextPort
  NeoForgeGameScreenClassifier

tianshu-echo/src/main/java/.../function/echo/bridge/
  TtsPresenceActivityBridge

tianshu-weaving/src/main/java/.../weaving/bridge/
  LlmPresenceActivityBridge

tianshu-adapter/1.21.1-neoforge/src/main/java/.../neoforge/event/
  NeoForgeWorldEventHooks
  NeoForgeAdvancementEventTracker

```

## 9. 当前完成度

已完成：

- 模块骨架
- 已拆成独立 universal 功能模组 `tianshu-presence`（两份清单 + 两个加载器入口）；内核 jar 不再包含映迹类，
  宿主代码对映迹零引用（`ClientPorts` + provider 自注册）
- 载荷、活动词汇与采集模型全部随模组走（`function.presence.payload` / `.model` / `.protocol` / `.context`）；
  载荷类型、能力名、topic 与 module id 也由映迹注册，内核只留机制。听澜/天枢以前置依赖引用；回响/织言只报告
  HUD 活动，走 `compileOnly` + `bridge` + `InstalledMods` 的联动边，映迹缺席时 bridge 为 NOOP
- HUD 状态展示
- Presence topic
- Presence capability
- IA / AX 接入 Presence 查询（IR 已退出这条链路）
- 旧的同步上下文桥已移除
- 世界事件 topic 已纳入 Presence 一期/二期范围（聊天作为事件类型并入）
- HUD 的表现计算与绘制调用位于映迹（`function/presence/hud`），落笔位于 `tianshu-adapter` 的 `neoforge/ui/hud`
  （`NeoForgeHudSurface` / `NeoForgeHudHost` 只处理渲染状态、门控、时钟与异常熔断）
- 映迹核心只输出 `PresenceHudDisplay`，并把它组合成 `HudLayer` 交给平台
- 映迹配置（HUD 开关/元素/尺寸/预设/位置）持久化在 `presence.properties`
- HUD shader 资源随映迹（`assets/tianshu_presence/shaders/core`），由 `PresenceHudShaders` 在模组入口向
  `HudShaderCatalog` 声明 program id 与资源 id；uniform 名和参数布局在 `PresenceHudProgram` /
  `PresenceHudShaderParams`，宿主只创建 `ShaderInstance` 并调用 binder，自身不保留 shader 文件，也不认识
  uniform 名；程序缺失时跳过图标绘制（没有 Java 回退）
- 世界退出会清空旧状态和排队查询，重新进入后建立新世界会话
- 上下文只在查询被回答时采集；同一 tick 的请求共享一次平台抓取；交互上下文摘要另走变化推送（`PresenceInteractionContextWatcher` + `PRESENCE.INTERACTION_CONTEXT`），不参与查询快照（§5.2）
- 预中标人与中标租期由听澜算出并通过 `PRESENCE.PARTNER` 写出（预中标人变化 / 中标含续租 / 租期到期三种时机），映迹只消费
- 伙伴徽标显示当前预中标或中标者，租约环按截止时间本地倒数；换人、续租及恢复显示的规则见 §5.4.3。
- 产品状态机只呈现显式活动；错误码、加载细节和调试信息不进入产品状态，运行时状况只表达能力可用性，并在恢复时撤回
- 设置页控制 HUD 总开关、图标、尺寸、预设和位置，不按来源过滤真实产品活动
- 内测调试页已可查看 ASR / IA / AX / LLM / TTS / Presence 最新模块状态
- 开口时冻结交互摘要，仲裁不再现取一次完整快照
- 三种款式均由 shader 绘制，六点加载与主形态在同一个程序内交接，详见 §5.3.1。
- `PresenceHudProgram` 是 uniform 契约的唯一位置：基座发布后，映迹新增/改名 uniform、增加参数或预设，只需更新映迹 jar 与 shader 资源，不需要更新基座
- 浏览器 HUD 预览工具（`tianshu-presence/tools/hud-preview`）可切换状态、预设、尺寸与伙伴标记，并查看生成模型和着色器

待实现：

- 五组 `runClient` 启动矩阵与实机 HUD 验收

待继续观察：

- 快照字段组是否还需要再收紧
- UI 是否需要进一步拆分
- 实机 shader 观感与性能，重点观察小尺寸图标的可读性、帧耗时及加载交接的连续性
- 伙伴标记实机可读性：准星扫过多个可 claim 实体时，图标切换是否刺眼；环与图标的重叠比例

## 10. 设计原则

1. 映迹核心位于 `tianshu-presence`（已独立成 universal 功能模组），NeoForge 只提供 Minecraft 状态读取与
   `HudSurface` / `HudHost` 的落笔实现。
2. 玩家可见状态要克制，优先轻量、短 TTL、可降级。
3. IA 只使用映迹提供的快照；IR 与天枢按需自采，不向映迹要第二次。
4. payload 只承载 DTO，不携带 Minecraft 活对象。
5. 业务 topic 由业务模块拥有，映迹只订阅或发布自己拥有的 topic。
6. 动态详细字段按请求捕获，没人请求不读取，不进行固定保鲜扫描；唯一例外是 §5.2 的预约摘要——它按变化推送，且不保温查询快照。
7. 协议处理线程不直接读取 Minecraft 活对象。
8. 采集和文本映射依赖 client 端口；NeoForge / Minecraft 版本敏感实现留在 adapter、event 和 UI 包。
9. HUD 的产品外观与帧组装属于映迹；像素、渲染状态与 GUI 门控属于平台（`HudSurface` 端口）。
10. 设置页只控制显示策略，不影响采集、协议订阅和状态生成。
11. shader / 动画参数属于具体 HUD 元素，不进入 Presence 协议和采集模型。
12. 内测调试视图只读观察现有状态缓存，不新增协议能力、不记录历史流水。

---

## 修订：聊天已并入世界事件

上文的「聊天消息独立 payload / topic」设计已被取代，据此实现的代码为：

- 删除 PresenceChatMessagePayload、PresenceChatMessageSink 与 PRESENCE.CHAT_MESSAGE topic；
- 聊天改为 PresenceWorldEventPayload 的 **EVENT_CHAT_MESSAGE（chat_message）事件类型**，
  值与其它世界事件同形：VALUE_SENDER_ID / VALUE_SENDER_NAME / VALUE_TEXT；
- 发布走世界事件 sink，消费方只按事件类型分支——消费侧（天枢）把 chat_message 送进近期对话，
  其它事件送进记忆。

理由：聊天本来就是"世界里发生了一件事"，独立的载荷让每个消费方都要在两套形状之间切换。

---

## 修订：伙伴标记拆成预中标人与中标人

先前的"空闲期每 500ms 刷新持有者"版本作废：

- 预中标人由上下文变化驱动（§5.2 的摘要），随时可变，没有租期、没有倒计时；
- 中标人由每轮仲裁驱动，按注册档位开租期，倒计时环走的是它；
- 广播归映迹所有：`PRESENCE.PARTNER` 取代对话域的 `DIALOGUE.OWNER_PREVIEW`，载荷 `PresencePartnerPayload` 由映迹定义，不进入对话契约；写它的仍然是听澜；
- 随之删除：500ms 轮询、打分等待、开口时的上下文补抓，以及"聆听开始"和"仲裁出结果"两次预览发布——后者本来也不该另发一次，中标会改写预中标状态，走的是同一条"变了才发"；
- 租期到期只排一次到期任务，且只在当前没有预中标人显示时才需要排。

---

## 修订：端口化（拆分阶段一）

为把映迹拆成可选功能模组，宿主能力全部改成端口；本文件上文里"由 NeoForge 直接绘制"的描述作废：

- **世界事件**：宿主生产者只产 api 的 `WorldEventPayload`（单次、`WorldEventTypes` 词表），经
  `WorldEventPublisher` 发布到 `GAME.WORLD_EVENT`；映迹订阅该 topic，在**消费侧**聚合成
  `PresenceWorldEventPayload` 再发 `PRESENCE.WORLD_EVENT`。聊天是同一条流里的事件类型。
- **采集**：`ClientGameContextPort` 六个方法（交互 / 状态 / 背包 / 装备 / 效果 / 环境），按请求分组采集，
  空世界降级；映迹不再认识 Minecraft 类型。
- **tick**：`TickSignals.TICK` 订阅制，`TianshuClientRuntime` 不再有 `tick()`。
- **输入门禁**：`RuntimeGates.setInputBlocked`，映迹只在变化时写，平台按键判定只读。
- **HUD**：api `HudSurface` / `HudLayer` / `HudHost` / `HudFrameContext` / `HudProgram` / `HudProgramId` /
  `HudUniformSink` / `HudAnchorEditor` / `HudAnchorView` / `HudAnchorPoint`；映迹拥有控制器、布局、视觉过渡、
  图标/伙伴标记渲染器与 uniform 绑定，宿主只剩 `NeoForgeHudHost`（图层、两套时钟、门控、异常熔断）、
  `NeoForgeHudSurface`（pose/深度/着色器/贴图解析/文本度量）与 `HudAnchorEditorScreen`。
- **配置**：HUD 七个键迁到 `presence.properties`（`PresenceModuleConfig`）。
- **会话**：`WorldSessionListener` 列表，客户端运行时不再点名映迹。
- **装配**：映迹在两个加载器入口里调用 `PresenceModuleRegistration.announce()`，把
  `PresenceModuleProvider` 注册进 `TianshuModuleProviderRegistry`；宿主只从注册表取工厂，代码里没有任何
  映迹类型。模块注册时加入 HUD 图层、开世界会话，停止时两者一并收回。
