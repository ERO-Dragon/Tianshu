# minecraft:task.inspect

读取当前调用者任务的状态和已运行时间。

## 调用示例

```json
{"id":"minecraft:task.inspect","args":{"taskId":"task-id"}}
```

## 返回示例

```json
{"ok":true,"result":{"found":true,"taskId":"task-id","tool":"minecraft:entity.mine","state":"RUNNING","elapsedMillis":2000}}
```
