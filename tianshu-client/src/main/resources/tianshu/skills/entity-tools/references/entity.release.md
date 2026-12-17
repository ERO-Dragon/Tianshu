# minecraft:entity.release

释放一具自己归属的身体，连同它的托管记录一起删除。

## 调用示例

```json
{"id":"minecraft:entity.release","args":{"body":"worker-2"}}
```

## 返回示例

```json
{"ok":true,"result":{"body":"worker-2","released":true}}
```

载体是被丢弃的，不是被杀死：随身物品不会掉在原地，背包也随之消失。要留东西就先用 `entity.drop` 或 `entity.transfer` 交出去。

只能释放自己归属的身体（`owner` 是自己）。别人的身体回 `body.controller.mismatch`；`id` 不对应任何活着的身体回 `body.target.required`——"不是你的"和"不在"是两个答案，别当成成功。

释放之后重进世界不会自己回来。被踢下线的 `human` 与释放不同：它还在记录里，需要模组调 `recall` 重新上线。
