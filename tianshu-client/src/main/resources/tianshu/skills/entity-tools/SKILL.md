---
name: entity-tools
description: 通过模组申请的 Minecraft 身体读取状态、感知周围环境并驱动该 NPC 行动。
metadata:
  share: all
  references: tools
---

# 实体操作

模组调用动作时，`body` 填自己申请的身体 ID。身体调用自身动作时可省略。用 `entity.list` 查看身体、归属和能力位，用 `entity.scan` 获取附近目标的实体 ID 或坐标。

从零开始要先有身体：`entity.spawn` 申请一具（放在玩家身边或指定坐标），返回的 `id` 就是后面所有动作要填的 `body`；不用了用 `entity.release` 释放。别去驱动 `owner` 不是自己的那一具。

服主为所有 NPC 设置生存或作弊上限。生存档允许身体原生能力，额外特权需要作弊档。

舟楫自带阅读器 `minecraft:capability.read`，无需单独订阅。省略 `id` 可列出当前可见能力，传技能 ID 读入口正文，传已订阅工具 ID 读调用说明。正文在 `result.text` 中。长技能文档可用 `page` 从第 1 页起读取。

```json
{"id":"minecraft:capability.read","args":{"id":"minecraft:entity.move"}}
```
