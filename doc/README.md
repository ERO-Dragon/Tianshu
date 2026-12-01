# 文档索引

> 唯一入口。**活文档**随代码更新；**历史**只读，不再改。
> 规则见文末 §维护规则；架构层从 19 篇瘦身到 7 篇（2026-11-16），旧文全部归档到 `history/`。

## 一、架构（3 篇，按职责分工，不重复）

> **文档跟着代码走**：舟楫自己的文档在 `Tianshu-ferry/doc/`，每个功能模组的文档在各自 worktree 的
> `doc/`（`Tianshu-<模组>/tianshu-<模组>/doc/`）。本仓库只留**跨仓库**的平台与适配层文档。**不设 history**：过时结论直接改掉，不归档。

| 文档 | 唯一职责 |
|---|---|
| [模块架构](architecture/模块架构.md) | **结构**：产物形态、模块职责、依赖模型、载荷归属、装配、边界门禁 |
| [多加载器与多版本](architecture/多加载器与多版本.md) | 三层怎么切、平台差异、加一个平台或版本的步骤（含版本矩阵结论） |
| [未完成事项](architecture/未完成事项.md) | 施工进度与收口条件（含实体层收口、作弊动作收口） |

## 二、平台参考

> 协议中心与模块宿主的文档随舟楫仓库走：`Tianshu-ferry/doc/协议中心.md`、`Tianshu-ferry/doc/模块宿主.md`。

| 文档 | 内容 |
|---|---|
| [弃用清单](api-deprecations.md) | 处于弃用期的条目与移除计划 |
| [外部接入指南](../EXTERNAL_INTEGRATION_GUIDE.md) | 第三方模组如何依赖天枢与应用接入 API |

## 三、功能模块文档

> 每个功能模组一个 worktree，文档随模组走：入口是该模组 worktree 根上的 `README.md` 与 `tianshu-<模组>/doc/`，模块自己维护里面的索引。
> 这些路径跨工作区，所以只写路径、不做相对链接。

| 模块 | 工作区 | 文档入口 |
|---|---|---|
| 听澜（语音输入） | `Tianshu-intake` | `tianshu-intake/doc/ASR_协议中心使用文档.md`、`tianshu-intake/doc/ASR_模块架构说明.md`、`tianshu-intake/doc/ia/IA_外部模组仲裁接入说明.md`、`tianshu-intake/doc/repair/IR_协议中心使用文档.md`、`tianshu-intake/doc/听澜游戏内测试说明.md`、`tianshu-intake/doc/听澜验收.md` |
| 回响（语音输出） | `Tianshu-echo` | `tianshu-echo/doc/TTS_协议中心使用文档.md`、`tianshu-echo/doc/TTS_模块架构说明.md`、`tianshu-echo/doc/TTS_云端后端接入计划.md`、`tianshu-echo/doc/TTS_低开销模型选型调研.md` |
| 织言（云端对话） | `Tianshu-weaving` | `tianshu-weaving/doc/LLM接口设计.md`、`tianshu-weaving/doc/libs接口设计.md`、`tianshu-weaving/doc/黑盒测试.md` |
| 天枢（对话助手） | `Tianshu-dubhe` | `tianshu-dubhe/doc/Dubhe_文档索引.md`（运行架构 / 事件系统 / 上下文编排 / 记忆策略 / Agent 与技能 / 搜索 / 对外接口） |
| 映迹（世界状态与 HUD） | `Tianshu-presence` | `tianshu-presence/doc/Presence_文档索引.md`（产品活动协议 / 模块设计） |
| 实验室（开发验收台） | `Tianshu-lab` | 无独立文档，验收用例在代码里 |

## 四、历史（只读）

> 各模组的实施记录随模组走：`Tianshu-weaving/tianshu-weaving/doc/history/`（织言清洁实施记录、早期 LLM GUI 设计稿）、
> `Tianshu-dubhe/tianshu-dubhe/doc/history/`（天枢设置页设计稿）、`Tianshu-intake/tianshu-intake/doc/review.md`。
> 留在这里的只有**不属于任何模组**的部分。

| 文档 | 是什么 |
|---|---|
| [版本功能矩阵](history/版本功能矩阵.md) | 各版本线实现了哪些功能面（结论已并入[多加载器与多版本](architecture/多加载器与多版本.md)） |
| [多版本实测记录](history/多版本实测记录.md) | 逐版本的 API 断点、构建插件坑与实测过程 |
| [libs-1.0.7-更新日志](history/libs-1.0.7-更新日志.md) | 底层库自身的变更记录 |

## 维护规则

1. **一种信息只有一个落点**：决策 → 职责边界；能力、工具与验收 → 智能体能力中心；进度 → 未完成事项；过程 → 各仓的 `doc/history/`。
   其余文档只能链接，不复述。前两个落点在 `Tianshu-ferry/doc/`，跨仓库只能写路径、不做相对链接。
2. 新增文档先判断属于"活 / 历史"，历史不再更新。
3. 活文档改动后，同步本索引与各模块索引里的链接。
4. **功能模块文档放该模组自己的 worktree**（`Tianshu-<模组>/tianshu-<模组>/doc/`），入口是该模组的 README；
   平台/适配层文档放本仓库 `doc/architecture/`；**舟楫自身**的文档放 `Tianshu-ferry/doc/`，跟基座代码一起改，那里不设 history。
5. 一次性审计、实测、进度报告写进该仓的 `doc/history/`，活文档只留当前规则与结论。