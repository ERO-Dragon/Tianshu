# 舟楫产品文档与实现复核

本轮以 1.21.1 Fabric、NeoForge 和共用的 API 为准。跨版本矩阵另按对应版本分支核对。这里只保留需要处理的差异。

## 影响运行的差异

| 优先级 | 场景与证据 | 收口条件 |
|---|---|---|
| 高 | Fabric 客户端带 Lab、服务端缺 Lab。产品手册 §3 承诺缺一侧拒绝连接。`LabFabricClient` 在配置阶段的 `READY` 手动调用 `handler.onDisconnect(...)`。在本项目使用的 Fabric Networking API 4.3.1 中，这个事件在构造 play 监听器前触发，回调不能取消后续协议切换。1.21.1 原版的该处理方法展示断开界面并清理客户端状态，没有直接关闭当前配置连接。此前缺 Lab 专服的日志在客户端显示提示后，20:18:05 仍记录了 `Dev joined the game`。 | 关闭这一轮实际使用的网络连接；用缺 Lab 的专服核对客户端提示、服务端玩家列表和登录事件，再验证齐装时能正常进服。 |
| 中 | 实体技能入口承诺身体调用自身时可省略 `body`。用 `ToolCaller.body(...)` 调公共入口 `TianshuTools.callJson` 实测，`entity.route {"action":"current"}` 和 `entity.input {"release":true}` 都返回 `INVALID_ARGS: args.body is required`。两个工具的 schema 把它写成必填，校验在 `ActorScope` 补入自身 ID 之前执行。 | 统一两项工具与其余身体工具的目标解析规则。由公共入口验证身体可省略 ID、模组须显式指定、身体指向其他目标仍被拒绝。 |

## 会误导接入者的文档

| 位置 | 与代码的差异 |
|---|---|
| 《实体》§2 | `marker` 被称作“原版标记”。1.21.1 新申请的 marker 只保存身体 ID、归属、维度和位置，不在世界里生成 `minecraft:marker`。应指引接入方按身体 ID 查询；`aMarkerIsABodyWithoutACarrier` 已验证世界中没有对应实体。 |
| 《实体操作》§4、实体技能 reference | 文档称 `custom` 与 `human` 的移动工具完整可用，又将 `entity.route` 概括为“只取路线”。1.21.1 中，声明了 MOVE 的内建 custom 可用原版导航执行步行，并可请求舟楫规划路径；`BodyRegistry.followRouteOnServer` 仅允许 human 执行传入的路径，`driveInput` 也只给已加载的 human 按键。human 的 `route` 支持 plan、follow、current、cancel。应按身体和操作逐项列出。 |
| 《舟楫》§1、§5 | 协议请求按能力 ID 找处理者，主题用于广播事件；总览统一写成了“按主题投递”。“刻意不做循环”也与工作流的条件回跳、自循环实现及 `WorkflowRoutingTest` 冲突。参数校验除类型和必填外，`ToolArgumentValidator` 还检查枚举、数组元素，以及声明禁止的额外属性。 |
| 《协议中心》的 `WorldFactsSource` | 该端口返回的 `WorldFacts` 只有世界种类、稳定身份、显示名、维度和可写标志。新文档把血量、饥饿、群系和死亡信息也列为它的输出，模组按此接口取不到这些数据。 |
| 《实体》§1、§3 | 同一页把 `EntityActions` 分别写成 12 和 14 个可选端口，接口实际为 14。外观也可经公共 `BodyActions` 绑定、清除和查询。表中 `entity.block.inspect`、`entity.item.inspect`、`entity.craft.available` 分别走 `BlockInspectPort`、`ItemInspectPort`、`RecipeAvailabilityPort`，接入方实现表内列出的身体端口不会接到这些调用。 |
| 《版本功能矩阵》、开发门禁 | 矩阵正文称合成和工作方块覆盖全部 43 个适配器，表中却将多行标为“不注册”。例如 `adapter/1.21.2` 的 Fabric 服务端处理器实际注册了 `CraftRecipeTool` 和 `BlockMachineTool`。当前版本分支的 Gradle 门禁只枚举本地适配器目录；应逐分支区分“已注册”“可执行”“已实机”，标明验证版本。 |
| Lab 缺装提示 | Fabric 使用了 `tianshu.lab.disconnect.peer_missing` 和 `tianshu.lab.disconnect.client_missing`，当前语言资源缺少这两个键。即使客户端装有 Lab 并选择中文，也只能显示英文后备文本。 |
