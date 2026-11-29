# IR 命名对象解析整改记录（2026-11-30）

> 历史：验收把问题跑出来了，又用一次性单测探针（词表含 `chest` / `diamond` / `diamond sword`）定位到规则本身。
> 结论已并入[听澜验收](../听澜验收.md) §5.3，本文只留过程，不再更新。

## 复现

**DEF-1 长句里一个名字要"两票"才进候选。** 候选计票按查询的 2–3 词 gram 命中次数算；查询 gram 数 ≥3 时，
候选必须 ≥2 票（`MIN_VOTES_FOR_MULTI_GRAM_QUERY = 2`）。一个名字在正常句子里通常只命中一个 gram → 1 票 → 被丢。
"活下来"的只是巧合：名字拼音不含 zh/ch/sh/eng/ing 时，重音回退变体与原文相同，同一 gram 被数两次。
探针实测：`打开箱子` / `我看到了箱子` 候选为空；`箱子` 单独说 1.000；`把钻石放进箱子` 只剩
`minecraft:chest 0.004`（"箱/子"无 zh/ch/sh，被数两票），`钻石`（shi→si）只 1 票被丢。

**DEF-2 英文名基本进不了候选。** 索引只建 2–3 token 的 gram：单词名（`chest`、`diamond`）产生不了 gram，
`rank("chest")`、`rank("open the chest")` 都是空；双词名 `diamond sword` 单说 0.850，但放进长句
（`put the diamond sword in the chest`）又只剩 0.064，靠 `chest` 里的 `ch` 触发重音双计才活下来。

**DEF-3 证据门槛只认汉字。** `hasPlausibleRepairEvidence` / `sharedHanCharacter` 要求原文与目标共享汉字，
纯英文句子没有任何汉字 → 英文名即使排进候选也拿不到证据，进不了 `objectMatches`。真机验证：注入
`diamond sword` 没有命中 `minecraft:diamond_sword`（`ACC-IR-4` 因此 FAIL）。

**DEF-4 一句话只交出一个对象。** fast-IR 只拦截 `ranked[0]` 生成一个 `ParseUnit`，`objectMatches` 来自修复提案，
而提案候选先被 DEF-1 的票数筛掉。

## 整改

候选计票不再因重音回退把同一 gram 数两次；两词以内的名字不再被要求两票；索引保留全部别名
（新增 `WrittenAliasIndex`），按原文位置做精确片段匹配，英文按完整词匹配（`chestnut` 不会命中 `chest`）；
精确片段与中文近音提案共用重叠消解，按原文顺序交出全部对象；单字中文别名只在有词边界时接受精确命中
（防止把"伽马"里的"马"当成实体）。`IRSnapshot.VERSION` 1→2，旧索引缓存自动重建，不会读旧算法结果。

## 回归与复验

单测新增中文长句、英文单词/多词别名、嵌套名、词内误报与快照恢复（听澜 221 条，218 通过 / 3 条原生推理冒烟跳过）。
游戏内两个加载器各一轮：听澜 11/11 PASS（`ACC-IR-1` 同句双对象、`ACC-IR-4` 英文双词名、`ACC-IR-5` 形近词不误命中），
报告 `acceptance-1795974524807.json`（NeoForge）与 `acceptance-1795974693827.json`（Fabric）。