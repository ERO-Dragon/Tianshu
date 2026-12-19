# minecraft:task.start

将一个已注册工具作为后台任务启动并立即返回 `taskId`。权限、工具开关和原工具参数仍按原工具检查。任务属于当前调用者，其他调用者不能读取或停止它。只适合消费方能继续接收新指令的长动作。舟楫不会在任务完成时推送结果或自动唤醒模型，消费方需要在合适时机使用同一调用者身份调用 `minecraft:task.result`。首次返回中的 `completionDelivery: "caller_query"` 表示结果由调用方主动查询。

## 调用示例

```json
{"id":"minecraft:task.start","args":{"tool":"minecraft:entity.mine","args":{"body":"worker-1","x":118,"y":52,"z":-30,"dimension":"minecraft:overworld"}}}
```

## 返回示例

```json
{"ok":true,"result":{"taskId":"task-id","tool":"minecraft:entity.mine","state":"RUNNING","startedAtMillis":1730000000000,"elapsedMillis":0,"completionDelivery":"caller_query"}}
```
