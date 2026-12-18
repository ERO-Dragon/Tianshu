# minecraft:server.gamerule

设置服务端支持的游戏规则。

## 调用示例

```json
{"id":"minecraft:server.gamerule","args":{"rule":"keepInventory","value":"true"}}
```

## 返回示例

```json
{"ok":true,"result":{"ok":true,"detail":"keepInventory is now true","report":{"subject":"WORLD","outcome":"DONE","attribution":"UNKNOWN","detail":"keepInventory is now true","gained":[],"lost":[],"drops":[],"blocks":[],"changed":false}}}
```

规则名区分大小写。使用服务端支持的布尔值，用 `detail` 核对写入结果。
