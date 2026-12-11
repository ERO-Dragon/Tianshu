# minecraft:entity.input

质子层：按住一个玩家会按的键。

`entity.move` 是“去那儿”，`entity.route` 是“走这条线”，这个工具是“现在按什么”。想组合平台没有的走法（边疾跑边起跳、贴边潜行、原地转身）时用它。

## 调用示例

往前按住、同时疾跑：

```json
{"id":"minecraft:entity.input","args":{"body":"worker-1","forward":1.0,"sprint":true}}
```

原地转身：

```json
{"id":"minecraft:entity.input","args":{"body":"worker-1","turn":0.5}}
```

松开：

```json
{"id":"minecraft:entity.input","args":{"body":"worker-1","release":true}}
```

## 返回示例

```json
{"ok":true,"result":{"held":true,"leaseSeconds":2,
  "input":{"forward":1.0,"strafe":0.0,"turn":0.0,"jump":false,"sneak":false,"sprint":true}}}
```

## 规则

- 输入是**逐 tick 的断言**，不是永久开关：每次 `drive` 都会续租，超过约两秒没有续租就自动松开落到中性输入。模块停用、客户端掉线这类“驱动方静默消失”不会留下一个一直往前跑的身体。
- `forward` / `strafe` / `turn` 取值 `-1..1`，超界会被截断；`jump` / `sneak` / `sprint` 是按键是否按住。
- 同一具身体的持续输入只有一个持有者：新的驱动方替换旧的。
- 取消、卸载、断线时平台负责松开，不需要调用方补偿。
- 能力位是 `MOVE`；只有拥有该身体的一方能按。

- 只有平台驱动的身体（`human`）有按键通道；`custom` 走原版导航，调用回 `UNSUPPORTED_ACTOR`。调用者就是这具身体自己时 `body` 可省略。
