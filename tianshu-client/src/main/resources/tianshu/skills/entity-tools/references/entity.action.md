# minecraft:entity.action

查询身体的长动作和跨调用物品使用状态。需要此身体的访问权。

## 调用

```json
{"id":"minecraft:entity.action","args":{"body":"worker-1"}}
```

## 返回

```json
{"ok":true,"result":{"body":"worker-1","operation":{"tool":"entity.mine","elapsedMillis":5400,"limitMillis":60000,"cancelable":true,"stopRequested":false,"progress":0.3},"itemHold":{"phase":"IDLE","sessionId":"","itemId":"","elapsedTicks":0,"limitTicks":0}}}
```

`operation` 仅在移动、采掘、物品使用等长工具占用身体时出现。`elapsedMillis` 是已耗时，`limitMillis` 是动作预算。只有能测量完成比例时才有 `progress`，范围为 0 到 1。另行提交的路线用 `entity.route` 的 `current` 查询。

`stopRequested` 表示已收到停止请求。决定后续动作前先等原调用的最终回执。跨调用使用以 `itemHold.phase` 为准，`UNSUPPORTED` 表示该身体不提供，`IDLE` 表示可用且尚无会话。`HOLDING` 时用当前 `sessionId` 调用 `entity.item.hold` 释放或取消。其余状态是最近一次结束的回执。
