# minecraft:entity.attack

让身体攻击指定实体。

## 调用示例

```json
{"id":"minecraft:entity.attack","args":{"body":"worker-1","entity":"a13bd57b-223e-4000-a694-e17ebec9672e"}}
```

## 返回示例

```json
{"ok":true,"result":{"outcome":"DONE","detail":"struck a13bd57b-223e-4000-a694-e17ebec9672e","report":{"subject":"BODY","outcome":"DONE","attribution":"EXACT","detail":"struck a13bd57b-223e-4000-a694-e17ebec9672e","gained":[],"lost":[],"drops":[],"blocks":[],"changed":false}}}
```

`entity` 填扫描返回的 `entityId`。`outcome` 表示是否击中。`report.held` 可核对武器耐久，目标血量用 `entity.inspect` 查询。徒手击中时，攻击者的 `changed` 仍可能为 `false`。
