# minecraft:server.difficulty

更改服务器难度。

## 调用示例

```json
{"id":"minecraft:server.difficulty","args":{"value":"normal"}}
```

## 返回示例

```json
{"ok":true,"result":{"ok":true,"detail":"difficulty is now normal","report":{"subject":"WORLD","outcome":"DONE","attribution":"UNKNOWN","detail":"difficulty is now normal","gained":[],"lost":[],"drops":[],"blocks":[],"changed":false}}}
```

可选 `peaceful`、`easy`、`normal`、`hard`。用 `detail` 核对难度。
