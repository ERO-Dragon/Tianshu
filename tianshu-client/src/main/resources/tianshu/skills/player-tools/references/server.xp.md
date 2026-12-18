# minecraft:server.xp

按等级增减玩家经验。

## 调用示例

```json
{"id":"minecraft:server.xp","args":{"levels":5}}
```

## 返回示例

```json
{"ok":true,"result":{"ok":true,"detail":"experience changed by 5 level(s)","report":{"subject":"PLAYER","outcome":"DONE","attribution":"EXACT","detail":"experience changed by 5 level(s)","body":{"id":"6f1c2b8e-6a51-4c2e-9f2f-1c1c2b8e6a51","kind":"PLAYER","dimension":"minecraft:overworld","x":120.5,"y":70,"z":-30.5,"yaw":0,"pitch":0,"health":20,"maxHealth":20,"foodLevel":20,"saturation":5,"air":300,"onFire":false,"inWater":false,"alive":true,"gameMode":"survival","motion":{"dx":0,"dy":0,"dz":0,"onGround":true,"blocked":false,"riding":false,"gliding":false},"message":"read"},"gained":[],"lost":[],"drops":[],"blocks":[],"changed":false}}}
```

负数扣除等级，重复成功调用会累加。用 `detail` 核对执行结果，经验等级未列入 `report.body`。
