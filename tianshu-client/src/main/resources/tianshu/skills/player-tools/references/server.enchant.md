# minecraft:server.enchant

为玩家主手物品附魔。

## 调用示例

```json
{"id":"minecraft:server.enchant","args":{"enchantment":"minecraft:unbreaking","level":1}}
```

## 返回示例

```json
{"ok":true,"result":{"ok":true,"detail":"enchanted the main hand with minecraft:unbreaking 1","report":{"subject":"PLAYER","outcome":"DONE","attribution":"EXACT","detail":"enchanted the main hand with minecraft:unbreaking 1","body":{"id":"6f1c2b8e-6a51-4c2e-9f2f-1c1c2b8e6a51","kind":"PLAYER","dimension":"minecraft:overworld","x":120.5,"y":70,"z":-30.5,"yaw":0,"pitch":0,"health":20,"maxHealth":20,"foodLevel":20,"saturation":5,"air":300,"onFire":false,"inWater":false,"alive":true,"gameMode":"survival","motion":{"dx":0,"dy":0,"dz":0,"onGround":true,"blocked":false,"riding":false,"gliding":false},"message":"read"},"gained":[],"lost":[],"drops":[],"blocks":[],"changed":true}}}
```

先核对主手物品、附魔 ID 和等级。`report.held.enchantments` 给出附魔后的等级。
