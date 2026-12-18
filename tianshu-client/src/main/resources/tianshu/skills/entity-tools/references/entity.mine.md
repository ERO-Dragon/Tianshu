# minecraft:entity.mine

用身体当前装备挖掘目标方块。

## 调用示例

```json
{"id":"minecraft:entity.mine","args":{"body":"worker-1","x":118,"y":52,"z":-30}}
```

## 返回示例

```json
{"ok":true,"result":{"outcome":"DONE","detail":"broke minecraft:oak_log at minecraft:overworld 118 52 -30","report":{"subject":"BODY","outcome":"DONE","attribution":"PARTIAL","detail":"broke minecraft:oak_log at minecraft:overworld 118 52 -30","gained":[],"lost":[],"drops":[{"itemId":"minecraft:oak_log","count":1}],"blocks":[{"x":118,"y":52,"z":-30,"before":"minecraft:oak_log[axis=y]","after":"minecraft:air"}],"changed":true}}}
```

用 `outcome` 判断是否挖成，用 `report` 决定下一步。

- `blocks` 给出目标格的前后状态，含方块 ID 和属性。`after` 为 `minecraft:air` 表示目标格已空。
- `drops` 记录破坏时在附近观察到的新掉落。用 `entity.pickup` 拾取，再看 `gained` 确认入包数量。
- `held.remainingDurability` 是主手工具的剩余耐久，`body` 是动作结束时的身体状态。

工具等待上限为 70 秒。采掘跨多个 tick，`PARTIAL` 表示期间的变化可能还有其他来源。若方块被他人挖走，失败回执中的 `report.blocks` 可核对现场。确认取消返回 `CANCELLED`，超时返回 `TIMEOUT`。

若等待上限到了而动作仍未结束，回 `TIMEOUT` 且 `unconfirmed=true`，此时动作仍可能执行。服务端缓存该调用期间，可在同一连接上使用相同 `requestId` 获取原结果。断线或缓存过期后，同一 ID 可能重新执行。先查询方块和背包，再决定是否重试。
