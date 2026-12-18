# minecraft:server.broadcast

向在线玩家发送系统公告。

## 调用示例

```json
{"id":"minecraft:server.broadcast","args":{"text":"测试服即将保存世界"}}
```

## 返回示例

```json
{"ok":true,"result":{"ok":true,"detail":"broadcast sent","report":{"subject":"WORLD","outcome":"DONE","attribution":"UNKNOWN","detail":"broadcast sent","gained":[],"lost":[],"drops":[],"blocks":[],"changed":false}}}
```

`detail` 确认公告已发送。
