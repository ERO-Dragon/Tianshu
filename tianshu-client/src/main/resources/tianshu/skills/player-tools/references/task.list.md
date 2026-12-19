# minecraft:task.list

列出当前调用者在本端启动的活动任务和短期保留的已完成任务。返回的任务只能由同一调用者继续查询或停止。

## 调用示例

```json
{"id":"minecraft:task.list","args":{}}
```

## 返回示例

```json
{"ok":true,"result":{"tasks":[{"taskId":"task-id","tool":"minecraft:entity.mine","state":"RUNNING","startedAtMillis":1730000000000,"elapsedMillis":2000}]}}
```
