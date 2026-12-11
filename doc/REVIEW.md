# 舟楫审查

> 只放**还没解决**和**还没议定**的事，一条一行；修掉或议定就删行，历史在 git 里。已修条目不再逐条留档。
> 怎么跑见 [验收](验收.md)，契约见 [智能体能力中心](核心/智能体能力中心.md)，已经验过的结论在 [验收](验收.md) §4。

## 目录

- [1. 未解决](#1-未解决)
- [2. 待验（已处理，缺环境）](#2-待验已处理缺环境)

## 1. 未解决

| id | 问题 |
|---|---|
| `ACC-USE-1` | 验收台“每个工具都能干自己的活”仍有一项没通，且每轮停在不同示例上（`entity.block.inspect` 越界探测已改成“什么都没有”，`entity.route`/`entity.input` 已修）。当前停在 `entity.place.line`：工具自己回 `FAILED the placement had no effect`（`BlockPlaceSource` 里 `BlockItem.useOn` 没有消耗动作），目标格是一格深的洞、朝向 up。这条现在是**平台侧**的放置上下文问题，不是场景问题：要按“点击格可替换时落在点击格本身”核对 `BlockPlaceContext` 的落点与手牌，并用 gametest 复现一洞一填 |
| `ENTITY-API-AUTH-1` | 授权现状：工具入口 `ActorScope` 查归属与能力，公开 `EntityActions`/动作端口收的 `ActorRef` 谁都能构造，直接 API 调用没有任何检查。**模型已定，不再加层**：真正算权限的只有**归属**一条（与车万女仆的 `ownerUUID == 调用玩家` 同构）；“能力位”是载体事实（回答“不支持”，不是拦人）；“档位”是服务器策略（只决定瞬移/飞行这类动作强度）。因此待做的只有一件事：把归属检查放进 API 入口共用的那一层，生存档与作弊档共用同一判断，不新造第二套概念 |
| `SIDE-CUSTOM-REG-1` | 舟楫本体保持可选连接；纯客户端模块可进无舟楫服务器；双端模块缺一侧须拒绝连接。三家加载器的表达方式已核实：NeoForge 用“payload 注册不加 `.optional()`”（Lab 已是），Forge 用 `displayTest=MATCH_VERSION`，**Fabric 没有声明机制，只能自己握手 + kick**。Fabric 之前失败的原因是检查时机——Fabric 自己在配置阶段 `canSend` 不可靠（fabric-api PR #3244 留着这条 TODO），要改成“服务端发 presence → 客户端回执 → 服务端在 `CONFIGURE` 用它确认过没回执就断开；客户端配置结束没收到 presence 就自断”。待做：Fabric 握手实现 + 两加载器的四种单侧组合验收 |
| `ROUTE-PERF-2` | 规划绝不加载区块这条已修：`standable`/`needsOpening`/`harmful`/`swimmable` 现在都先查 `isLoaded`，搜索走到加载边界就停（34/34 gametest）。仍缺压测数字：不可达目标、极限距离、多个 Human 同时请求路线时的服务端 tick 峰值，以及 24,000 节点上限是否该按实测下调 |

## 2. 待验（已处理，缺环境）

| id | 已处理 | 缺什么 |
|---|---|---|
| `OWN-1` | 客户端驱动与释放均核对模组与申请人 UUID，换模组的拒绝已实机复核（`body.controller.mismatch`，坐标不变） | 增强后的 `=persist` → 保存退出 → `=persist-check` 待实机复跑，核对带申请人 UUID 的身体重开后 `bodyId`、归属模组、申请人都不变，且归属模组可驱动、其它模组被拒 |
