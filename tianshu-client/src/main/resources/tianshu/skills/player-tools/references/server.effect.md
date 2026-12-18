# minecraft:server.effect

给予玩家状态效果，或清除效果。

## 调用示例

```json
{"id":"minecraft:server.effect","args":{"effect":"minecraft:speed"}}
```

## 返回示例

```json
{"ok":true,"result":{"ok":true,"detail":"effect minecraft:speed for 30s","report":{"subject":"PLAYER","outcome":"DONE","attribution":"EXACT","detail":"effect minecraft:speed for 30s","body":{"id":"6f1c2b8e-6a51-4c2e-9f2f-1c1c2b8e6a51","kind":"PLAYER","dimension":"minecraft:overworld","x":120.5,"y":70,"z":-30.5,"yaw":0,"pitch":0,"health":20,"maxHealth":20,"foodLevel":20,"saturation":5,"air":300,"onFire":false,"inWater":false,"alive":true,"gameMode":"survival","motion":{"dx":0,"dy":0,"dz":0,"onGround":true,"blocked":false,"riding":false,"gliding":false},"message":"read"},"gained":[],"lost":[],"drops":[],"blocks":[],"changed":false}}}
```

默认持续 30 秒，效果放大值为 0。`effect` 为 `clear` 会清除全部效果。用 `detail` 核对执行结果，`report.body` 仅含玩家的基础状态。
