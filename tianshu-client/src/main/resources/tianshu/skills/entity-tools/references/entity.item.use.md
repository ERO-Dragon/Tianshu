# minecraft:entity.item.use

使用身体主手的物品。对方块使用时给全 `x/y/z`，对空气使用时省略坐标。

## 调用

```json
{"id":"minecraft:entity.item.use","args":{"body":"worker-1","holdTicks":0}}
```

## 返回

```json
{"ok":true,"result":{"outcome":"DONE","detail":"used minecraft:snowball","report":{"subject":"BODY","outcome":"DONE","attribution":"EXACT","detail":"used minecraft:snowball","gained":[],"lost":[{"at":{"index":2},"itemId":"minecraft:snowball","count":1}],"drops":[],"blocks":[],"changed":true}},"durationMs":5}
```

需要 `USE` 和 `INVENTORY`。即时使用直接结算。持续使用可用 `holdTicks` 指定按住时长，最多 100 tick，传 0 使用默认时长。工具等待上限为 25 秒。

`report.lost` 记录消耗量，`held` 可核对剩余物品和耐久。`NO_EFFECT` 表示未生效。调用失败时按 `message` 检查主手、距离和维度。

若等待上限到了而动作仍未结束，回 `TIMEOUT` 且 `unconfirmed=true`：这时**动作可能还在跑**，用同一 `requestId` 再问一次，不要发新的请求（否则同一格会被挖两次）。
