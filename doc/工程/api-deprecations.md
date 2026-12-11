# API 弃用清单

> 规则见 `Tianshu-ferry/doc/核心/智能体能力中心.md` §7（对外 API 的兼容承诺）。每一项都必须写清"替代项 + 引入版本 + 计划移除版本"；
> `2.0.0` 窗口按本表逐条移除，并在发布说明里给迁移方法。

当前没有处于弃用期的条目。

| 名称 | 类型 | 替代项 | 引入版本 | 计划移除 | 说明 |
|---|---|---|---|---|---|
| `BlockInteractPort.interact(String, BlockInteractRequest)` | 方法 | `interact(ActorRef, BlockInteractRequest)` | 1.0.0 | 2.0.0 | 玩家回落桥；全部 adapter 分支实现 Actor 版本后删除 |
| `ContainerTransferPort.transfer(String, ContainerTransferRequest)` | 方法 | `transfer(ActorRef, ContainerTransferRequest)` | 1.0.0 | 2.0.0 | 同上 |
| `CraftPort.craft(String, CraftRequest)` | 方法 | `craft(ActorRef, CraftRequest)` | 1.0.0 | 2.0.0 | 同上 |
| `BlockMachinePort.operate(String, MachineOpRequest)` | 方法 | `operate(ActorRef, MachineOpRequest)` | 1.0.0 | 2.0.0 | 同上 |

## 登记方式

1. 在代码里保留旧名（`PayloadType.alias(old, new)`；capability/topic 旧名保留转发），并加 `@Deprecated`（若为 Java 类型）。
2. 在 `NeoForgeClientBootstrap` 的弃用诊断之外，本表登记一行。
3. 到达计划的移除版本（只能是 `MAJOR`）时，删除旧名与本行。
