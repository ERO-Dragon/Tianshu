# 映迹联合验收问题记录

2026-11-30 联合验收（舟楫 × 映迹 × 天枢）现存问题。已通过的用例、截图与时间线不在此列。

## 存在的问题

### 1. `PRS-AC-009` 客户端侧检测的三类事件不带玩家

**现象**：`container_open`（累计 39 次）、`dimension_changed`（2 次）、`boss_engage`（1 次）全部 `player=-`，其中 `container_open` 连维度也为空。

**附带**：`dimension_changed` 的 `dimensionName` 是英文 `The Nether`，而客户端语言为中文。

**影响**：这三类事件进不了"谁做的"判定，天枢侧无法归因；本地化不一致会让同一维度出现两种叫法。

**归属**：映迹（客户端侧采集）。

### 2. `PRS-AC-010` `eat_food` 的数量是剩余堆数

**现象**：连续吃两个西瓜片，两次事件的 `values.count` 分别是 `64` 和 `63`——那是手上剩的堆数，不是本次吃掉的数量（应为 `1`）。

**连带影响**：映迹按 `values` 完全相同折叠 occurrence，堆数每次都变，同一种食物的连续进食**永远不会折成一组**：

```
agg kind=eat_food total=2
agg.group[0] count=1   agg.group[0].count=64
agg.group[1] count=1   agg.group[1].count=63
```

**对比**：`item_crafted` 的 `count=4`（本次产出）、`trade` 的 `count=1` 语义都正确，只有 `eat_food` 取了堆大小。

**归属**：映迹（采集口径）。

### 3. `PRS-AC-011` 状态文字元素超出设计形态（左下角深色面板）

**现象**：游戏内左下角常驻一个深色面板，显示"正在听你说 / 正在思考 / 正在回复"等文案。

**与设计的差距**：设计文档只有三处提到"状态文字"——两个类名（`PresenceStatusTextElementController` / `PresenceStatusTextElementRenderer`）、`PresenceHudSettings` 里的开关、"`LISTENING` 时 HUD 显示聆听文字"；**没有规定形态**：没有底板、没有位置、没有配色。

实现自己定了：`PANEL_LEFT = 12`、底边距 18、`0x8A071116` 深色底、底边一条 `0xD0A7F3FF` 高亮线。HUD 其余部分都是纯图标、无底板，这个带底板的栏位与整体风格不一致。

**决定（2026-11-30，持有人）**：彻底删除该元素。本轮只记录，代码与设计文档均未改动。

**归属**：映迹。

### 4. `PRS-AC-012` 稀有物品拾取没有产出 `rare_item`

**现象**：捡起一个**下界之星**，采集端产出的是 `item_pickup`：

```
raw kind=item_pickup source=core.host player=380df991 dim=minecraft:overworld
raw.value count=1
raw.value itemId=minecraft:nether_star
raw.value itemName=\u4E0B\u754C\u4E4B\u661F
agg kind=item_pickup source=module.presence player=380df991 total=1
```

**实现现状**：`GameFactCollector` 里确有该判断（`rare(original) ? EVENT_RARE_ITEM : EVENT_ITEM_PICKUP`，`rare()` 判 `Rarity.RARE/EPIC`）。`rare_item` 是舟楫协议词汇表声明的类型（`WorldEventTypes.EVENT_RARE_ITEM`），两端采集器都实现了，天枢也有映射——因此这不是可删的死代码。

**推测**：要么这条拾取走的是另一个不判稀有的回调，要么 `original` 在判定时不是玩家真正拿走的那一份。

**影响**：稀有发现落进"频繁、弱化"的策略行，与代码注释里"稀有发现值得单独一句"的意图相反。

**归属**：舟楫（采集产线）。

### 5. 观察（非映迹）：`ACC-DLG-5` 两轮复现失败

**现象**：`the owner can extend the processing window and release the session :: extend=false release=true`，Fabric 上两轮都失败；同批 `ACC-USE-1` 一轮失败一轮通过，判为不稳定用例。

**归属**：听澜 / 对话协议一侧。

## 附：单人环境无法覆盖（非缺陷，待有条件补测）

- `friend_join` / `friend_leave`：需要第二名玩家进服再退出。
- 六类交互逐项切换（主手、装备、准星实体、屏幕、潜行、交互键）：需要持续按住与实体瞄准的输入。
- 性能对照：只有一个"静止 20 秒"采样点（CPU 59.3%、工作集 1917 MB、线程 120、G1 已用 847 MB），无开/关 HUD 对照，帧时间未测。