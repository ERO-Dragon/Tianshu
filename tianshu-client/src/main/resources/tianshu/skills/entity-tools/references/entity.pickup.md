# minecraft:entity.pickup

拾取身体周围的掉落物。

## 调用示例

```json
{"id":"minecraft:entity.pickup","args":{"body":"worker-1","radius":3}}
```

## 返回示例

```json
{"ok":true,"result":{"items":[{"itemId":"minecraft:raw_iron","count":3}],"report":{"subject":"BODY","outcome":"DONE","attribution":"EXACT","detail":"1 stack(s) picked up","gained":[{"at":{"index":11},"itemId":"minecraft:raw_iron","count":3}],"lost":[],"drops":[],"blocks":[],"changed":true},"reason":"NONE"}}
```

按 `items` 核对实际拾取量。`reason` 为 `NONE` 表示已全部拾取，`NOTHING_IN_RANGE` 表示范围内没有可拾取的物品，`NO_SPACE` 表示仍有物品放不下。部分拾取时，`items` 和 `report.gained` 会列出已入包的部分。
