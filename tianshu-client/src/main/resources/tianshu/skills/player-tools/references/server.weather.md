# minecraft:server.weather

设置当前世界的天气。

## 调用示例

```json
{"id":"minecraft:server.weather","args":{"weather":"rain"}}
```

## 返回示例

```json
{"ok":true,"result":{"ok":true,"detail":"weather set to rain","report":{"subject":"WORLD","outcome":"DONE","attribution":"UNKNOWN","detail":"weather set to rain","gained":[],"lost":[],"drops":[],"blocks":[],"changed":false}}}
```

可选 `clear`、`rain`、`thunder`。用 `world.info` 确认天气。
