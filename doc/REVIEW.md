# 舟楫审查

> 只放**还没解决**和**还没议定**的事，一条一行；修掉或议定就删行，历史在 git 里。已修条目不再逐条留档。
> 怎么跑见 [验收](验收.md)，契约见 [智能体能力中心](核心/智能体能力中心.md)，已经验过的结论在 [验收](验收.md) §4。

## 目录

- [1. 未解决](#1-未解决)
- [2. 待验（已处理，缺环境）](#2-待验已处理缺环境)

## 1. 未解决

| id | 问题 |
|---|---|
| `ACC-USE-1` | 验收台自身：`replant_oak` 参考工作流把目标方块算到洞外，`entity.block.inspect` 回“the block is out of reach” | 30 个身体工具现在都能在自己的示例上作答（含 `entity.route`、`entity.input`）；剩下的唯一抱怨是验收台自己那支参考工作流选了一个够不着的方块。要修的是验收台的场景清理，不是舟楫 |

## 2. 待验（已处理，缺环境）

| id | 已处理 | 缺什么 |
|---|---|---|
| `OWN-1` | 客户端驱动与释放均核对模组与申请人 UUID，换模组的拒绝已实机复核（`body.controller.mismatch`，坐标不变） | 增强后的 `=persist` → 保存退出 → `=persist-check` 待实机复跑，核对带申请人 UUID 的身体重开后 `bodyId`、归属模组、申请人都不变，且归属模组可驱动、其它模组被拒 |
| `MOT-1` | `ActorMotion` 挂到 `ActorStatus`：位置、速度、着地、被挡、骑乘、滑翔一次读出 | 真机核对读数：疾跑、跳跃、顶着墙三种情况下 `blocked` 与 `onGround` 是否符合预期 |
| `PBD-PATH-1` | 玩家型身体在真实地形走完一条带转向绕障的路线 | 机制已通：平台自己 tick 玩家型身体，`entity.move` 走“规划 + 按键”。证据：gametest `heldInputMovesAPlayerBody`、`aHumanBodyWalksToADestinationThroughTheRoutePort`（7 格全自动）、`aDeclaredBodyWalksUpAOneBlockStep`、`aRouteComesBackAsStraightLines`、`aRouteThroughAClosedDoorSaysToOpenIt`。仍缺：真实地形里的一段证据——验收台 `ACC-HUM-1` 因出生点四周不可走而 SKIP（验收台在这一侧没法整平地面），要补得先给验收台准备场地的能力 |
