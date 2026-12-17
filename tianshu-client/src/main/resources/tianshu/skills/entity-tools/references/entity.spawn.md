# minecraft:entity.spawn

向服务端申请一具身体，返回它的 id 和归属。不给坐标时放在发起请求的玩家身边。

## 调用示例

```json
{"id":"minecraft:entity.spawn","args":{"kind":"custom"}}
```

## 返回示例

```json
{"ok":true,"result":{"id":"worker-2","owner":"tianshu","operator":false,"dimension":"minecraft:overworld","x":118.5,"y":64.0,"z":-30.5,"capabilities":["INVENTORY","LOOK","MINE","MOVE","PLACE","USE"],"nativeMovementModes":["WALK"]}}
```

`kind` 可填内建的 `custom`、`marker`、`human`，或 `<模组>:<名称>` 这种由模组声明的类型。别人模组声明的类型归别人申请，填了会回 `body.kind.foreign`。

**归属**：谁申请就归谁，返回里的 `owner` 是归属模组。只有归属方能驱动和释放这具身体；玩家直接发起时归属平台，同时记下这位玩家，别的人接管不了。

**位置**：`dimension`、`x`、`y`、`z` 要给就三个一起给，只给一半会被拒。都不给时按服务端的记录放在请求玩家当前所在位置；调用没有玩家（服务端智能体自己发起）时必须给坐标。

返回的形状和 `entity.list` 的行一致，所以申请完不需要再列一次表：拿 `id` 就能调 `entity.move`、`entity.mine` 这些动作，用 `capabilities` 判断它支持哪些。新身体的背包是空的，要工具和材料得先给它。

申请成功不等于持久：重进世界后用 `entity.list` 认回同一个 `id`。不想再用了用 `entity.release` 释放。
