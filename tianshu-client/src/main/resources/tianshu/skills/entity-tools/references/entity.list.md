# minecraft:entity.list

列出当前调用者有权访问的身体及其归属、维度、坐标和能力位。

## 调用示例

```json
{"id":"minecraft:entity.list","args":{}}
```

## 返回示例

```json
{"ok":true,"result":{"bodies":[{"id":"e94a5615-532d-41d4-8a95-c6b178500663","owner":"examplemod","operator":false,"dimension":"minecraft:overworld","x":118.5,"y":64.0,"z":-30.5,"capabilities":["ATTACK","INVENTORY","LOOK","MINE","MOVE","PLACE","USE"],"nativeMovementModes":[]}]}}
```

用 `capabilities` 判断支持的动作。`nativeMovementModes` 列出原生移动方式。`human` 由平台控制行走，这个列表为空，仍可使用 `entity.move`。

`owner` 表示归属模组。模组只看到自己的身体，代表玩家调用时还须匹配申请玩家。玩家直接调用时，列表也可包含受信任或开放访问的身体。可访问并不授予释放权限。

未加载的 `custom` 暂时不显示，离线的 `human` 仍可列出。
