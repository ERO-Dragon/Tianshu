# minecraft:entity.equip

将身体背包中的物品装备到指定位置。

## 调用示例

```json
{"id":"minecraft:entity.equip","args":{"body":"worker-1","slot":2,"target":"main"}}
```

## 返回示例

```json
{"ok":true,"result":{"target":"MAIN_HAND","inventorySlot":2,"itemId":"minecraft:iron_pickaxe","count":1,"report":{"subject":"BODY","outcome":"DONE","attribution":"EXACT","detail":"equipped minecraft:iron_pickaxe to main","gained":[],"lost":[],"drops":[],"blocks":[],"changed":true}}}
```

`target` 可选 `main`、`offhand`、`head`、`chest`、`legs`、`feet`。选择有物品的背包槽位。换装时随身总量可以保持不变，`report.held` 可核对当前主手。
