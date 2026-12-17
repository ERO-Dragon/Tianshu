# minecraft:entity.release

释放自己向舟楫申请的身体。随身物品不会掉落，需要保留时先用 `entity.drop` 或 `entity.transfer` 移出。

## 调用示例

```json
{"id":"minecraft:entity.release","args":{"body":"e94a5615-532d-41d4-8a95-c6b178500663"}}
```

## 返回示例

```json
{"ok":true,"result":{"body":"e94a5615-532d-41d4-8a95-c6b178500663","released":true}}
```

释放成功后托管记录删除，重进世界也不会恢复。离线的 `human` 也可释放。

- `body.controller.mismatch` 表示归属模组不符。`body.access.denied` 表示申请玩家不符。
- `body.target.required` 表示舟楫没有这具身体的托管记录。第三方自行管理的实体由原模组释放。
- `body.target.unloaded` 表示 `custom` 载体尚未加载。记录已保留，等区块加载后用原 ID 重试。
