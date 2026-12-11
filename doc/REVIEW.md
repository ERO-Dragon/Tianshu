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
| `MOT-1` | `ActorMotion` 挂到 `ActorStatus`：位置、速度、着地、被挡、骑乘、滑翔一次读出 | 已验：顶墙时位置不再推进（gametest `aBodyPushedAgainstAWallStopsThere`）、按住前进能走出 1.5 格且起跳后离地（`heldInputMovesAndLiftsTheBody`）。仍缺两件：① `ActorMotion.blocked` 还没接线，现在只能从“按住前进但位置不动”间接判断；② 疾跑读数不能用 `isSprinting`，服务端 `Player` 每 tick 自己重算这个标志，外置按键置不住它，要暴露“正在疾跑”得读水平速度 |
