# minecraft:item.inspect

检查自己某个位置的物品属性和耐久：包裹里的槽位，或身上穿着的位置。

## 调用示例

```json
{"id":"minecraft:item.inspect","args":{"slot":2}}
```

## 返回示例

```json
{"ok":true,"result":{"at":{"index":2},"itemId":"minecraft:iron_pickaxe","count":1,"maxStackSize":1,"damageable":true,"damage":12,"maxDamage":250,"remainingDurability":238,"customName":"","enchantments":[],"components":[],"message":""}}
```

`slot` 与 `equip` 二选一，给出两个或都不给会被拒。先从 `inventory.inspect` 取实际位置，寻址和它一致：包裹里的给 `slot`，身上穿的给 `equip`（head、chest、legs、feet、offhand）。空槽无法检查。
