# minecraft:task.stop

请求协作停止当前调用者的任务。它不会回滚已经发生的世界变化，停止是否完成要以原工具结果为准。

## 调用示例

```json
{"id":"minecraft:task.stop","args":{"taskId":"task-id"}}
```

## 返回示例

```json
{"ok":true,"result":{"found":true,"taskId":"task-id","state":"RUNNING","stopRequest":"ACCEPTED"}}
```
