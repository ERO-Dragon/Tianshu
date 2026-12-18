# minecraft:entity.give

将背包物品投放到目标脚边。

## 调用示例

```json
{"id":"minecraft:entity.give","args":{"body":"worker-1","slot":2,"count":1,"target":"Alex"}}
```

## 返回示例

```json
{"ok":true,"result":{"itemId":"minecraft:bread","dropped":1,"report":{"subject":"BODY","outcome":"DONE","attribution":"EXACT","detail":"dropped 1 minecraft:bread","gained":[],"lost":[{"at":{"index":2},"itemId":"minecraft:bread","count":1}],"drops":[{"itemId":"minecraft:bread","count":1}],"blocks":[],"changed":true}}}
```

`target` 填同维度、4 格内的玩家名或实体 UUID，`slot` 范围为 0–35。`dropped` 和 `report.drops` 表示已落在目标脚边的数量。对方仍需拾取。
