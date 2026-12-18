# minecraft:server.teleport

将玩家传送到当前维度的绝对坐标。

## 调用示例

```json
{"id":"minecraft:server.teleport","args":{"x":120,"y":70,"z":-30}}
```

## 返回示例

```json
{"ok":true,"result":{"ok":true,"detail":"teleported","report":{"subject":"PLAYER","outcome":"DONE","attribution":"EXACT","detail":"teleported","body":{"id":"6f1c2b8e-6a51-4c2e-9f2f-1c1c2b8e6a51","kind":"PLAYER","dimension":"minecraft:overworld","x":120,"y":70,"z":-30,"yaw":0,"pitch":0,"health":20,"maxHealth":20,"foodLevel":20,"saturation":5,"air":300,"onFire":false,"inWater":false,"alive":true,"gameMode":"survival","motion":{"dx":0,"dy":0,"dz":0,"onGround":true,"blocked":false,"riding":false,"gliding":false},"message":"read"},"gained":[],"lost":[],"drops":[],"blocks":[],"changed":true}}}
```

用 `report.body` 中的维度和 `x/y/z` 核对实际落点。
