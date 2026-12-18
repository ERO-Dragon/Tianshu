# minecraft:entity.look

让身体面向指定世界坐标。

## 调用示例

```json
{"id":"minecraft:entity.look","args":{"body":"worker-1","x":118,"y":52,"z":-30}}
```

## 返回示例

```json
{"ok":true,"result":{"outcome":"DONE","detail":"facing 118 52 -30","report":{"subject":"BODY","outcome":"DONE","attribution":"EXACT","detail":"facing 118 52 -30","gained":[],"lost":[],"drops":[],"blocks":[],"changed":true}}}
```

目标须与身体同维度。用 `report.body.yaw` 和 `report.body.pitch` 核对实际朝向。
