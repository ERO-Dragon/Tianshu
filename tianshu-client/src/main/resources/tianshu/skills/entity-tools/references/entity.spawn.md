# minecraft:entity.spawn

向服务端申请一具身体。把返回的 `id` 填入后续动作的 `body`，按 `capabilities` 选择可用动作。

## 调用示例

```json
{"id":"minecraft:entity.spawn","args":{"kind":"human"}}
```

## 返回示例

```json
{"ok":true,"result":{"id":"e94a5615-532d-41d4-8a95-c6b178500663","owner":"examplemod","operator":false,"dimension":"minecraft:overworld","x":118.5,"y":64.0,"z":-30.5,"capabilities":["ATTACK","INVENTORY","LOOK","MINE","MOVE","PLACE","USE"],"nativeMovementModes":[]}}
```

`kind` 必填。

- `human` 以玩家身份加入世界，可走路和操作物品。
- `marker` 只记录位置，无法执行动作。
- `custom` 是通用载体，服务端注册了身体类型才可用。未注册时返回 `body.kind.invalid`。
- `<模组>:<名称>` 由声明该类型的模组申请。其他模组申请会收到 `body.kind.foreign`。

省略位置时使用请求玩家的当前位置。指定位置时必须同时提供 `dimension`、`x`、`y`、`z` 四项。没有关联玩家的服务端调用必须指定位置。

`owner` 是申请模组的 ID。玩家直接申请时归属 `tianshu_ferry`。代表玩家申请时，服务端同时记录该玩家。保存世界后可用 `entity.list` 按原 ID 找回已加载的身体。
