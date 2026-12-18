# minecraft:server.gamemode

设置玩家的游戏模式。

## 调用示例

```json
{"id":"minecraft:server.gamemode","args":{"value":"survival"}}
```

## 返回示例

```json
{"ok":true,"result":{"ok":true,"detail":"gamemode is now survival","report":{"subject":"PLAYER","outcome":"DONE","attribution":"EXACT","detail":"gamemode is now survival","body":{"id":"6f1c2b8e-6a51-4c2e-9f2f-1c1c2b8e6a51","kind":"PLAYER","dimension":"minecraft:overworld","x":120.5,"y":70,"z":-30.5,"yaw":0,"pitch":0,"health":20,"maxHealth":20,"foodLevel":20,"saturation":5,"air":300,"onFire":false,"inWater":false,"alive":true,"gameMode":"survival","motion":{"dx":0,"dy":0,"dz":0,"onGround":true,"blocked":false,"riding":false,"gliding":false},"message":"read"},"gained":[],"lost":[],"drops":[],"blocks":[],"changed":true}}}
```

可选 `survival`、`creative`、`adventure`、`spectator`。用 `report.body.gameMode` 核对切换结果。
