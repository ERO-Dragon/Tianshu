# minecraft:server.give

向玩家发放物品。

## 调用示例

```json
{"id":"minecraft:server.give","args":{"item":"minecraft:torch","count":8}}
```

## 返回示例

```json
{"ok":true,"result":{"ok":true,"detail":"gave 8 minecraft:torch","report":{"subject":"PLAYER","outcome":"DONE","attribution":"EXACT","detail":"gave 8 minecraft:torch","body":{"id":"6f1c2b8e-6a51-4c2e-9f2f-1c1c2b8e6a51","kind":"PLAYER","dimension":"minecraft:overworld","x":120.5,"y":70,"z":-30.5,"yaw":0,"pitch":0,"health":20,"maxHealth":20,"foodLevel":20,"saturation":5,"air":300,"onFire":false,"inWater":false,"alive":true,"gameMode":"survival","motion":{"dx":0,"dy":0,"dz":0,"onGround":true,"blocked":false,"riding":false,"gliding":false},"message":"read"},"gained":[{"at":{"index":9},"itemId":"minecraft:torch","count":8}],"lost":[],"drops":[],"blocks":[],"changed":true}}}
```

`report.gained` 记录实际入包的数量和槽位。放不下的部分落在玩家脚边，记录在 `report.drops` 中。
