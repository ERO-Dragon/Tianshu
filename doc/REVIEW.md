# 舟楫审查

> 只放**还没解决**和**还没议定**的事，一条一行；修掉或议定就删行，历史在 git 里。已修条目不再逐条留档。
> 怎么跑见 [验收](验收.md)，契约见 [智能体能力中心](核心/智能体能力中心.md)，已经验过的结论在 [验收](验收.md) §4。

## 目录

- [1. 未解决](#1-未解决)
- [2. 待验（已处理，缺环境）](#2-待验已处理缺环境)

## 1. 未解决

| id | 问题 |
|---|---|
| `ACC-USE-1` | 验收台自身：`replant_oak` 参考工作流把目标方块算到洞外，`entity.block.inspect` 回“the block is out of reach”。30 个身体工具现在都能在自己的示例上作答（含 `entity.route`、`entity.input`），剩下的唯一抱怨是这支参考工作流本身选了个够不着的方块；要修的是验收台的场景清理，不是舟楫 |
| `ENTITY-API-AUTH-1` | 所有权和能力检查目前在工具入口（`ActorScope`）执行；公开的 `EntityActions`/动作端口只接收可由调用方构造的 `ActorRef`，直接 API 调用不会核验请求模组是否拥有该身体，也不会统一核验其能力。第三方模组可绕过工具入口驱动或操作其他模组的身体，违背“模组只能驱动自己的 NPC”；授权与能力校验需要落在所有入口共用的服务边界。 |
| `SIDE-CUSTOM-REG-1` | 规则已定：舟楫客户端需要、服务端可选（不装只是降级）；纯客户端模块可进非舟楫服务器；双端模块缺装即拒绝该玩家连接。**不自建握手**——生态里的做法是让加载器的通道清单替你判：`TianshuNetwork` 现在整份 `registrar(...).optional()`，所以双端模块无从强制；应给双端模块各注册一个**必需**通道（`registrar(...)` 不带 `.optional()`），缺一侧时加载器自己以 `mismatched mod channel list` 拒绝（Create 就是双端必需）。待办：模块单侧/双端标定 + 必需通道 + 验收矩阵两条单侧安装用例 |

## 2. 待验（已处理，缺环境）

| id | 已处理 | 缺什么 |
|---|---|---|
| `OWN-1` | 客户端驱动与释放均核对模组与申请人 UUID，换模组的拒绝已实机复核（`body.controller.mismatch`，坐标不变） | 增强后的 `=persist` → 保存退出 → `=persist-check` 待实机复跑，核对带申请人 UUID 的身体重开后 `bodyId`、归属模组、申请人都不变，且归属模组可驱动、其它模组被拒 |
| `MOT-1` | `ActorMotion` 挂到 `ActorStatus`：位置、速度、着地、被挡、骑乘、滑翔一次读出 | 已验：顶墙时位置不再推进（gametest `aBodyPushedAgainstAWallStopsThere`）、按住前进能走出 1.5 格且起跳后离地（`heldInputMovesAndLiftsTheBody`）。仍缺两件：① `ActorMotion.blocked` 还没接线，现在只能从“按住前进但位置不动”间接判断；② 疾跑读数不能用 `isSprinting`，服务端 `Player` 每 tick 自己重算这个标志，外置按键置不住它，要暴露“正在疾跑”得读水平速度 |
