# minecraft:entity.route

路线层：规划一条路线、读取正在走的路线、把调用方自己的路线交给平台执行、或取消。

对“走到那儿”用 `entity.move`；这个工具回答的是“它打算怎么走”，并且允许调用方看见、改写、自己造一条路线再交回来。

## 调用示例

规划：

```json
{"id":"minecraft:entity.route","args":{"body":"worker-1","action":"plan","x":118,"y":64,"z":-31}}
```

读取当前路线：

```json
{"id":"minecraft:entity.route","args":{"body":"worker-1","action":"current"}}
```

交给平台执行一条自建路线（每个节点自带动作类型）：

```json
{"id":"minecraft:entity.route","args":{"body":"worker-1","action":"follow","nodes":[
  {"x":118.5,"y":64,"z":-30.5,"step":"walk"},
  {"x":119.5,"y":65,"z":-30.5,"step":"jump"},
  {"x":120.5,"y":63,"z":-30.5,"step":"drop"}
]}}
```

取消：

```json
{"id":"minecraft:entity.route","args":{"body":"worker-1","action":"cancel"}}
```

## 返回示例

```json
{"ok":true,"result":{"planned":true,"route":{"dimension":"minecraft:overworld","nodes":[
  {"x":118.5,"y":64,"z":-30.5,"step":"walk"},
  {"x":118.5,"y":65,"z":-29.5,"step":"jump"}
]}}}
```

读取与执行返回 `walking`（`following` / `arrived` / `failed` / `cancelled` 或 `false`）、已到达的节点序号 `node`、总节点数 `nodes`，以及路线本身。

## 规则

- 节点坐标是**世界坐标**，`+0.5` 是方块中心；每个节点的 `step` 表示**从上一个节点怎么到它**：`walk` 走、`jump` 起跳、`drop` 落、`swim` 游泳。自己造路线时写错 `step` 不会报错，但身体会按错的意图动。
- `follow` 不带 `nodes` 时先按 `x/y/z` 规划再执行，等同于 `entity.move` 的两步拆开。
- 终态会**保留**到下一次路线被替换或取消为止，所以 `current` 能读到“上次走到了哪里、为什么停下”。
- 只有拥有该身体的一方形能调用；能力位是 `MOVE`（能被移动），不是“会自己找路”——会不会找路看 `entity.list` 的 `nativeMovementModes`。
- **`plan` 谁都能用，`follow` / `current` / `cancel` 只有平台驱动的身体（`human`）能用**：`custom` 走原版导航，平台没有它的输入通道，`follow` 回 `ROUTE_UNSUPPORTED`。
- 调用者就是这具身体自己时，`body` 可以省略；模组或玩家驱动身体时必须写明目标 ID。
- 规划与执行都在服务端；这一端没有世界时回 `UNAVAILABLE`。