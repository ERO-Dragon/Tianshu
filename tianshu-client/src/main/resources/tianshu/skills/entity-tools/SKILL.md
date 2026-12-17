---
name: entity-tools
description: 申请、查询和释放 Minecraft 身体，感知周围环境并驱动 NPC 行动。
metadata:
  share: all
  references: tools
---

# 实体操作

用 `entity.list` 查看已有身体、归属和能力。需要新身体时用 `entity.spawn` 申请，把返回的 `id` 填入后续动作的 `body`。用 `entity.scan` 查附近目标。确认不再需要身体和随身物品后，用 `entity.release` 释放。

模组只能管理自己申请的身体。代表玩家调用时还要匹配申请玩家。服务端身体调用自身动作时可省略 `body`，申请和释放须由模组或玩家发起。

服主为所有 NPC 设置生存或作弊上限。生存档允许身体原生能力，额外特权需要作弊档。

舟楫自带阅读器 `minecraft:capability.read`，无需单独订阅。省略 `id` 可列出当前可见能力，传技能 ID 读入口正文，传已订阅工具 ID 读调用说明。正文在 `result.text` 中。长技能文档可用 `page` 从第 1 页起读取。

```json
{"id":"minecraft:capability.read","args":{"id":"minecraft:entity.move"}}
```
