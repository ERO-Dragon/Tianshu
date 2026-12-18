# minecraft:server.setblock

在指定坐标设置一个方块。

## 调用示例

```json
{"id":"minecraft:server.setblock","args":{"x":120,"y":64,"z":-30,"block":"minecraft:stone"}}
```

## 返回示例

```json
{"ok":true,"result":{"ok":true,"detail":"placed minecraft:stone at 120 64 -30","report":{"subject":"BLOCK","outcome":"DONE","attribution":"EXACT","detail":"placed minecraft:stone at 120 64 -30","gained":[],"lost":[],"drops":[],"blocks":[{"x":120,"y":64,"z":-30,"before":"minecraft:air","after":"minecraft:stone"}],"changed":true}}}
```

核对目标位置和方块 ID，已有方块可能被替换。`report.blocks` 给出目标格的前后状态。若原本就是目标状态，操作可成功且 `changed` 为 `false`。
