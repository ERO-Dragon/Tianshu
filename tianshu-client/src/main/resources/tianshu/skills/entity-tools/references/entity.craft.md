# minecraft:entity.craft

使用身体背包中的材料，按指定配方合成一次。

## 调用

```json
{"id":"minecraft:entity.craft","args":{"body":"worker-1","recipeId":"minecraft:iron_pickaxe"}}
```

## 返回

```json
{"ok":true,"result":{"itemId":"minecraft:iron_pickaxe","count":1,"crafted":true,"message":"crafted","report":{"subject":"BODY","outcome":"DONE","attribution":"EXACT","detail":"crafted","gained":[{"at":{"index":0},"itemId":"minecraft:iron_pickaxe","count":1}],"lost":[{"at":{"index":9},"itemId":"minecraft:iron_ingot","count":3},{"at":{"index":10},"itemId":"minecraft:stick","count":2}],"drops":[],"blocks":[],"changed":true}},"durationMs":12}
```

从 `entity.craft.available` 获取配方 ID。身体需要 `INVENTORY` 能力。失败时检查材料和附近的工作台。

`lost` 和 `gained` 按物品 ID 记录随身数量的净变化。放不下的产物或余料记在 `drops` 中。
