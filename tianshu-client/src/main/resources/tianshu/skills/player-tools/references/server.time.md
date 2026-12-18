# minecraft:server.time

设置当前世界时间。

## 调用示例

```json
{"id":"minecraft:server.time","args":{"time":"noon"}}
```

## 返回示例

```json
{"ok":true,"result":{"ok":true,"detail":"time set to 6000","report":{"subject":"WORLD","outcome":"DONE","attribution":"UNKNOWN","detail":"time set to 6000","gained":[],"lost":[],"drops":[],"blocks":[],"changed":false}}}
```

可选 `day`、`noon`、`night`、`midnight` 或 `ticks:<数值>`。

26.1.x 使用当前维度的默认时钟。缺少时钟或指定时刻时返回 `UNAVAILABLE`。原版末地可用 `ticks:<数值>`，下界无法设置时间。
