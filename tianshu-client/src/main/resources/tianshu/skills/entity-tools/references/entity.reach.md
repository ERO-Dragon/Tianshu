# minecraft:entity.reach

检查身体当前是否满足某个动作的主要前置条件，包括目标可用性和距离。它不检查目标遮挡，只读世界，不预留目标，也不保证下一 tick 仍然可执行，实际动作必须再次检查。

支持 `mine`、`attack`、`place` 和 `interact`。按动作填写对应目标字段。

## 调用示例

```json
{"id":"minecraft:entity.reach","args":{"body":"worker-1","action":"mine","x":118,"y":52,"z":-30,"dimension":"minecraft:overworld"}}
```

## 返回示例

```json
{"ok":true,"result":{"code":"PREFLIGHT_PASSED","detail":"the block is in range","dimension":"minecraft:overworld","distance":3.2,"maximumDistance":6.0,"checkedAtMillis":1730000000000}}
```

`PREFLIGHT_PASSED` 只表示当前检查通过。目标消失、身体移动、区块卸载、库存变化或权限变化后，动作仍可能失败。`OUT_OF_REACH`、`TARGET_UNLOADED`、`TARGET_MISSING`、`ITEM_MISSING` 和 `ACTION_NOT_POSSIBLE` 应作为重新移动、查询或换工具的依据。

