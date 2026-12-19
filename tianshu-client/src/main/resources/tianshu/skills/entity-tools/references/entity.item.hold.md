# minecraft:entity.item.hold

让身体持续使用主手物品，期间可用 `entity.look` 转向、`entity.gaze` 观察，再决定释放或取消。先用 `entity.action` 确认支持。需要 `USE` 和 `INVENTORY`。

## 调用

```json
{"id":"minecraft:entity.item.hold","args":{"body":"worker-1","action":"start"}}
```

## 返回

```json
{"ok":true,"result":{"phase":"HOLDING","sessionId":"draw-1","itemId":"minecraft:bow","elapsedTicks":0,"limitTicks":400}}
```

1.21.1 内建 `human` 需先用 `entity.equip` 选中快捷栏 0 至 8 的槽位，拉弓还需要箭。`custom` 和 `marker` 的 `entity.action` 查询返回 `itemHold.phase = UNSUPPORTED`，尝试启动时返回 `UNSUPPORTED_ACTOR`。即时使用或指定单次按住时长用 `entity.item.use`。

`start` 只调用一次。用返回的 `sessionId` 结束原会话，`release` 触发正常松手动作，`cancel` 直接停用。举盾时长、箭的力度及命中由游戏判定。

```json
{"id":"minecraft:entity.item.hold","args":{"body":"worker-1","action":"release","sessionId":"draw-1"}}
```

```json
{"id":"minecraft:entity.item.hold","args":{"body":"worker-1","action":"cancel","sessionId":"draw-1"}}
```

`RELEASED` 表示已经松手，`CANCELLED` 表示已取消，`FINISHED` 表示物品自然用完。换手、离线等中断返回 `INTERRUPTED`。最多持续 400 tick 或 20 秒，先到上限时自动取消，返回 `TIMED_OUT`。检查终态 `report` 核对这段时间的背包变化。新会话开始前，重复结束同一会话会取回同一回执。旧 ID 无法操作新会话。
