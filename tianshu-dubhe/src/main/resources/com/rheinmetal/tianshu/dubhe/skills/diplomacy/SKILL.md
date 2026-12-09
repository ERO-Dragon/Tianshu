---
name: diplomacy
description: 外交：把一件事交给别的模组办，或按需查进度。只投递和查进度，不替对方做事；细节按需读 references。
---
# 外交

要让别的模组办事时用本技能。你没有实体，也不直接构造协议消息——只会四件事：**发现、看参数、投递、查进度**，都由 `relay` 完成。

## 最短往返

```text
relay {"action":"list"}                      → targets / taskEntries
relay {"action":"describe","target":"maid:task"} → attributes
relay {"action":"submit","target":"maid:task","task":"把主屋的原木搬到仓库"}
                                             → {"outcome":"OK","taskId":"t-9"}
玩家问进度：relay {"action":"progress","target":"maid:reader","taskId":"t-9"}
                                             → RUNNING / DONE / UNKNOWN
```

`targets` 是可**读**的材料，`taskEntries` 才是可**投**的入口——把说明书当投递口，任务会被当文字丢掉。

## 硬规则

1. **只回收执**：拿到 `taskId` 是“对方接了”，不是“办完了”。
2. **不轮询**：只在玩家问起或对方回报时才查。
3. **不编进度**：`UNKNOWN` 就如实说对方没说。
4. **不承诺没投出去的事**：没有 `taskId` 就不能说“我让人去办了”。
5. **不伪造身份**：用你自己的身份和允许的档位；被拒就是被拒。

## 按需参考

- 两个清单的区别：`references/discovery.md`
- 投递的完整参数：`references/relay.md`
- 查进度与三态：`references/progress.md`
- 权限与边界：`references/permissions.md`
- 失败怎么说：`references/failures.md`

读法：带参数 `{"reference": "references/relay.md"}` 再调用一次本技能；不要一次全读。