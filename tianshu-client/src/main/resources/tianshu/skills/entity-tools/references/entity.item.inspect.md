# minecraft:entity.item.inspect

读取身体某个位置的物品属性：包裹里的槽位，或身上穿着的位置。

## 调用

```json
{"id":"minecraft:entity.item.inspect","args":{"body":"worker-1","equip":"head"}}
```

## 返回

```json
{"ok":true,"result":{"at":{"equip":"head"},"itemId":"minecraft:iron_helmet","count":1,"maxStackSize":1,"damageable":true,"damage":12,"maxDamage":165,"remainingDurability":153,"customName":"","enchantments":[],"components":[],"message":""},"durationMs":3}
```

`slot` 与 `equip` 二选一，给出两个或都不给返回 `INVALID_ARGS`。`equip` 取 head、chest、legs、feet、offhand。空槽或没人穿在那里也返回 `INVALID_ARGS`，消息会说清是空槽还是没穿。

寻址和 `entity.inventory` 一致：`at.index` 对应的给 `slot`，`at.equip` 对应的给 `equip`。耐久看 `remainingDurability`，附魔和组件按 ID 返回。
