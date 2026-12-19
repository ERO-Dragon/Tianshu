---
name: task-tools
description: 跟踪由当前调用者启动的工具任务，查询进度与结果，或请求协作停止。
metadata:
  share: all
  references: tools
---

# 工具任务

`minecraft:task.*` 管理工具调用的任务生命周期，不绑定玩家或某一种实体。`minecraft:task.start` 可以包装任何当前调用者有权使用的已注册工具，例如 `minecraft:entity.mine`。任务归发起调用者所有，后续查询和停止须使用同一调用者身份。

只有消费方可以继续接收调用，并能在合适时机主动查询结果时，才用 `minecraft:task.start`。任务完成时舟楫不会推送结果或自动唤醒模型。用 `minecraft:task.list` 或 `minecraft:task.inspect` 查看状态，用 `minecraft:task.result` 读取最终工具回执，用 `minecraft:task.stop` 请求协作停止。停止不会回滚已发生的世界变化，最终状态以原工具回执为准。

按需读取单个任务工具的参数和返回说明：

```json
{"id":"minecraft:capability.read","args":{"id":"minecraft:task.start"}}
```
