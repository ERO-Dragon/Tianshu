# minecraft:task.result

读取当前调用者任务的原始工具回执。任务仍在执行时返回 `resultAvailable=false`，完成后返回 `result`。

## 调用示例

```json
{"id":"minecraft:task.result","args":{"taskId":"task-id"}}
```

## 返回示例

```json
{"ok":true,"result":{"found":true,"taskId":"task-id","state":"COMPLETED","resultAvailable":true,"result":{"ok":true}}}
```
