# minecraft:entity.list

列出当前身体及其归属、维度、坐标和能力位。

## 调用示例

```json
{"id":"minecraft:entity.list","args":{}}
```

## 返回示例

```json
{"ok":true,"result":{"bodies":[{"id":"worker-1","owner":"tianshu","operator":false,"dimension":"minecraft:overworld","x":118.5,"y":64.0,"z":-30.5,"capabilities":["MOVE"],"nativeMovementModes":["WALK"]}]}}
```

用 capabilities 判断支持的动作，nativeMovementModes 列出生存档原生移动方式。owner 是这具身体归属的模组：只有归属方能驱动和释放它，模组驱动时还须满足归属检查。

列表里的身体来自模组自己的申请（`entity.spawn`），也可能是别的模组已经放下的伙伴。要一具新的，用 `entity.spawn`；用完的，用 `entity.release`。
