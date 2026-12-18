# 映迹（Presence）文档索引

本目录收纳映迹自己的文档。跨模块的协议、宿主与迁移记录留在各自目录，这里只给入口。代码与测试是行为的事实来源；设计文档冲突时以代码为准。

## 文档一览

| 文档 | 管什么 | 什么时候看它 |
|---|---|---|
| [Presence_游戏内反馈与交互上下文模块设计](Presence_游戏内反馈与交互上下文模块设计.md) | 模块定位、三期规划、协议入口、产品状态图标、伙伴标记、伙伴回复气泡建设方案、交互上下文、与 IA/IR 的关系、当前 NeoForge 结构与完成度、设计原则 | 要改模块边界、HUD 表现、伙伴回复、伙伴标记或交互上下文时 |
| [Presence_产品活动协议使用文档](Presence_产品活动协议使用文档.md) | 产品活动 payload、主状态语义、发布与结束规则、并发与展示、世界生命周期、内置模块约定 | 要让模块接入 HUD 活动，或排查状态不出现、不消失、被 TTL 清掉时 |
| [Presence_语音轮次准星上下文提需](Presence_语音轮次准星上下文提需.md) | 记录语音交互摘要、世界会话状态、采样时序与按需查询的跨模块边界 | 要调整听澜语音上下文协作或映迹查询能力时 |
| [Presence_联合验收问题记录](Presence_联合验收问题记录.md) | 与舟楫联合验收的问题与复验记录，包含修复归属、复验结果和待补测项 | 要判断某一版能不能对外说"验收通过"，或接手 `PRS-AC-*` 问题时 |
| [HUD 浏览器预览](../tools/hud-preview/README.md) | 不启动游戏查看状态、款式、图标与伙伴标记；模型和着色器如何从源码生成 | 调 HUD 视觉、改 shader 或验证交接动画时 |

## 跨模块文档入口

| 文档 | 与映迹的关系 |
|---|---|
| `Tianshu-ferry/doc/核心/协议中心.md` | `PRESENCE.*` topic、载荷与投递策略的注册表（跨仓库，写路径） |
| [模块架构](../../../Tianshu/doc/architecture/模块架构.md) | 映迹在依赖矩阵中的位置与职责 |
| [模块架构](../../../Tianshu/doc/architecture/模块架构.md) §9 | 语言分片、shader 资源与模块清单文件的归属 |
| [模块架构](../../../Tianshu/doc/architecture/模块架构.md) | 宿主如何装配、绘制和门控映迹 |

## 建议阅读顺序

1. 先读模块设计，理解映迹回答什么、不回答什么。
2. 要接模块或排查活动状态，读产品活动协议。
3. 调 HUD、伙伴标记或 shader，读模块设计 §5 与 HUD 预览 README。
4. 跨模块契约以协议中心为准；历史决策看拆分实施记录。
5. 要核对 `PRS-AC-*` 的修复状态或查待补测项，先读联合验收问题记录。

## 构建与验证

在工作区的 `Tianshu-adapter` 目录运行以下命令。

```powershell
.\gradlew.bat :tianshu-presence:test
.\gradlew.bat :tianshu-presence:check
.\gradlew.bat :tianshu-presence:exportHudPreviewAssets
```

`exportHudPreviewAssets` 重新生成 HUD 预览页面里的模型块与着色器块；改过 HUD 却忘记生成时，
`check` 中的 `PresenceHudPreviewAssetTest` 会失败，而不是让页面悄悄过期。命令行与门禁细节不进模块 README。

## 写作约定

- **行为以代码为准**：字段、默认值、时序都以当前实现为准；设计文档描述意图与权衡。
- **协议只登记一次**：topic、payload 字段和投递策略在协议中心登记；本目录引用，不另立第二套。
- **HUD 预览是生成物**：改 HUD 后运行 `.\gradlew.bat :tianshu-presence:exportHudPreviewAssets`，不要手改页面里的生成块。
- **不写版本号**：文档描述当前状态，历史交给版本库。
