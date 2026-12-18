# minecraft:entity.use

让身体与目标实体交互。

## 调用示例

```json
{"id":"minecraft:entity.use","args":{"body":"worker-1","entity":"a13bd57b-223e-4000-a694-e17ebec9672e"}}
```

## 返回示例

```json
{"ok":true,"result":{"outcome":"DONE","detail":"used on minecraft:cow","report":{"subject":"BODY","outcome":"DONE","attribution":"EXACT","detail":"used on minecraft:cow","gained":[],"lost":[],"drops":[],"blocks":[],"changed":false}}}
```

`entity` 填扫描返回的 `entityId`。先确认身体主手持有目标需要的物品。按 `outcome` 判断是否生效，`report.body` 和 `report.held` 可核对交互后的身体和主手状态。
