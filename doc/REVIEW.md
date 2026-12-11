# 舟楫审查

> 只放**还没解决**和**还没议定**的事，一条一行；修掉或议定就删行，历史在 git 里。已修条目不再逐条留档。
> 怎么跑见 [验收](验收.md)，契约见 [智能体能力中心](核心/智能体能力中心.md)，已经验过的结论在 [验收](验收.md) §4。

## 目录

- [1. 未解决](#1-未解决)
- [2. 待验（已处理，缺环境）](#2-待验已处理缺环境)

## 1. 未解决

| id | 问题 |
|---|---|
| `SIDE-CUSTOM-REG-1` | 双端强制已落地并在 Fabric 真机复验：<br>**双端齐全** 进服成功（服务端 `Dev joined the game`）<br>**服务端有、客户端无** 进不去——Fabric 的注册表同步先拒（`Received unknown remote registry entries from server`，3 个未知条目），我们的 `canSend` 判断是同一时刻的第二道；对不注册内容的双端模块，`hello` 握手才是那道闸<br>**服务端无、客户端有** 由我们自断，提示原文 `This client runs Tianshu Lab but this server does not: install the bench on both sides, or remove it here.`<br>**纯客户端进无舟楫服** 同上一条路径。负载名 `tianshu_lab:hello`；NeoForge 用不带 `.optional()` 的必需配置通道。仍需：NeoForge 侧的“缺客户端”方向未单独实机（只有一台机器） |

## 2. 待验（已处理，缺环境）

暂无。
