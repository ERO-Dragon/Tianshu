# minecraft:entity.item.use

使用身体主手的物品。对方块使用时给全 `x/y/z`，对空气使用时省略坐标。

要在按住期间观察、调整准星，再决定是否松手时，用 `entity.action` 查询支持情况，再调用 `entity.item.hold`。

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

若等待上限到了而动作仍未结束，回 `TIMEOUT` 且 `unconfirmed=true`，此时动作仍可能执行。服务端缓存该调用期间，可在同一连接上使用相同 `requestId` 获取原结果。断线或缓存过期后，同一 ID 可能重新执行。先查询物品状态，再决定是否重试。
