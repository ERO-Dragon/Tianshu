# minecraft:entity.place

用身体背包中的物品在目标位置放置方块，需有 `PLACE` 能力。

## 调用

```json
{"id":"minecraft:entity.place","args":{"body":"worker-1","item":"minecraft:torch","x":120,"y":64,"z":-30,"face":"up"}}
```

## 返回

```json
{"ok":true,"result":{"blockId":"minecraft:torch","x":120,"y":64,"z":-30,"placed":true,"message":"placed","report":{"subject":"BODY","outcome":"DONE","attribution":"EXACT","detail":"placed","gained":[],"lost":[{"at":{"index":2},"itemId":"minecraft:torch","count":1}],"drops":[],"blocks":[{"x":120,"y":64,"z":-30,"before":"minecraft:air","after":"minecraft:torch"}],"changed":true}},"durationMs":6}
```

`face` 可选 `up/down/north/south/east/west`。省略时按身体站位决定朝向。失败时检查物品、距离和区块加载状态。

`report.blocks` 给出实际放置位置的前后状态，`lost` 记录消耗量。把物品移到快捷栏再放置，只计本次消耗。
