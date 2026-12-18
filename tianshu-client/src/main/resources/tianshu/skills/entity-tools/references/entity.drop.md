# minecraft:entity.drop

将身体背包指定槽位的物品丢到地上。

## 调用示例

```json
{"id":"minecraft:entity.drop","args":{"body":"worker-1","slot":2,"count":1}}
```

## 返回示例

```json
{"ok":true,"result":{"itemId":"minecraft:bread","dropped":1,"report":{"subject":"BODY","outcome":"DONE","attribution":"EXACT","detail":"dropped 1 minecraft:bread","gained":[],"lost":[{"at":{"index":2},"itemId":"minecraft:bread","count":1}],"drops":[{"itemId":"minecraft:bread","count":1}],"blocks":[],"changed":true}}}
```

`slot` 范围为 0–35。用 `dropped` 核对数量，`lost` 和 `drops` 分别记录同一批物品的扣除和落地。
