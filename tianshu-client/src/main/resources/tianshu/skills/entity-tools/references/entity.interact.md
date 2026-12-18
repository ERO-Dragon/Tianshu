# minecraft:entity.interact

用身体操作可触及的按钮、拉杆、门、活板门或栅栏门。

## 调用

```json
{"id":"minecraft:entity.interact","args":{"body":"worker-1","x":121,"y":64,"z":-30}}
```

## 返回

```json
{"ok":true,"result":{"blockId":"minecraft:oak_door","interacted":true,"message":"operated","report":{"subject":"BODY","outcome":"DONE","attribution":"EXACT","detail":"operated","gained":[],"lost":[],"drops":[],"blocks":[{"x":121,"y":64,"z":-30,"before":"minecraft:oak_door[facing=north,half=lower,hinge=left,open=false,powered=false]","after":"minecraft:oak_door[facing=north,half=lower,hinge=left,open=true,powered=false]"}],"changed":true}},"durationMs":4}
```

需要 `USE` 能力。`interacted` 为 `false` 时检查 `message`。`report.blocks` 包含方块属性，门的开合可比较 `before` 和 `after` 中的 `open`。
