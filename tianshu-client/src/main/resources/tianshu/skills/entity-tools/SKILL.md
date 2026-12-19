---
name: entity-tools
description: 申请、查询和释放 Minecraft 身体，感知周围环境并驱动 NPC 行动。
metadata:
  share: all
  references: tools
---

# 实体操作

用 `entity.action` 查看正在执行的长动作、停止请求和物品使用会话。需要拉弓后瞄准或持续举盾时，使用 `entity.item.hold`，凭 `sessionId` 松手或取消。

`entity.action` 查询实体动作本身。只有消费方能继续接收调用、且需要跟踪一次耗时工具调用时，才用通用的 `minecraft:task.*`。任务按发起调用者管理，不属于实体自身的动作状态，也适用于玩家工具。调用条件和生命周期见 `tianshu:task-tools`。

用 `entity.list` 查看已有身体、归属和能力。需要新身体时用 `entity.spawn` 申请，把返回的 `id` 填入后续动作的 `body`。用 `entity.gaze` 查询当前视线首先命中的方块或实体。用 `entity.scan` 按 ID、标签或实体 UUID 搜索附近目标，并检查 coverage 中的 `mayOmitCloserResults`，确认已发现的最近命中是否可能漏掉更近目标。只有 `nextPageToken` 非空时才继续读取同一份扫描快照。确认不再需要身体和随身物品后，用 `entity.release` 释放。

模组只能管理自己申请的身体。代表玩家调用时还要匹配申请玩家。服务端身体调用自身动作时可省略 `body`，申请和释放须由模组或玩家发起。

服主为所有 NPC 设置生存或作弊上限。生存档允许身体原生能力，额外特权需要作弊档。

动作回执在成功结果的 `result.report` 中，失败时如有观测则在顶层 `report` 中。`changed` 表示观察到了变化，成败看 `ok` 和动作结果。`attribution` 为 `EXACT` 时可归因于本次动作，`PARTIAL` 时可能包含同期变化，`UNKNOWN` 时观测不足。`body` 和 `held` 按可用性返回，示例可省略。

舟楫自带阅读器 `minecraft:capability.read`，无需单独订阅。省略 `id` 可列出当前可见能力，传技能 ID 读入口正文，传已订阅工具 ID 读调用说明。正文在 `result.text` 中。长技能文档可用 `page` 从第 1 页起读取。

```json
{"id":"minecraft:capability.read","args":{"id":"minecraft:entity.move"}}
```
