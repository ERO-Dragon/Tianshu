# 外部能力需求

## HUD 文字缩放绘制与测量

### 提出方与使用场景

- 提出方：映迹（Presence）
- 场景：伙伴回复气泡允许玩家调整字体大小。映迹通过舟楫的 `HudHost` / `HudSurface` 绘制，不能直接依赖 Minecraft 字体、GUI、pose stack 或渲染 API。

### 现状与缺口

`HudSurface` 已提供当前字体的 `textWidth`、`lineHeight`、`text` 和矩形 `fill`。它可以测量和绘制默认字号文本，但没有缩放绘制与对应测量接口。只缩放绘制会令换行宽度和行距错误；由映迹直接操作游戏字体或 pose stack 则会绕过舟楫的渲染状态边界。

### 需求

在舟楫 HUD API 中提供与当前字体一致的缩放文字能力，使功能模组可：

- 按给定字号比例绘制单行文字；
- 以相同字号比例测量文字宽度与行高，供断行和布局使用；
- 继续使用 GUI 逻辑像素坐标，不接触平台字体、矩阵或渲染类型；
- 安全处理非法比例，并保证 pose、混合与其它渲染状态在正常返回和异常路径都正确恢复；
- 在所有支持的加载器和游戏版本中保持测量、绘制及资源包字体行为一致。

需求不限定具体方法签名。请舟楫维护者一并考虑 API 兼容策略，避免现有 `HudSurface` 实现者因新增抽象方法无法编译或运行。缩放绘制与测量必须作为同一能力交付，不能让调用方只获得其中一项。

### 验收条件

1. 功能模组只通过舟楫公开 API 绘制并测量多个字号的文本，编译期不需要 Minecraft GUI 或字体类。
2. 每个受支持的适配器中，测量宽度与实际绘制结果一致，行高按字号缩放；多行断行不溢出指定逻辑像素宽度。
3. GUI 缩放、资源包字体或语言重载后，测量结果与实际绘制同步更新。
4. 非有限数、零或负比例被一致且安全地处理，不造成崩溃、状态残留或无界缓存增长。
5. 旧版现有 HUD 调用保持原行为，舟楫 API 的兼容处理有明确验证。

### 关联

- 映迹使用方设计：`Tianshu-presence/tianshu-presence/doc/Presence_游戏内反馈与交互上下文模块设计.md` §5.5.4。
- 当前 API：`tianshu-api/src/main/java/com/rheinmetal/tianshu/api/client/host/hud/HudSurface.java`。

### 舟楫交付与接入

1.21.1 的 Fabric 和 NeoForge 共用 `ScalableTextSurface`。在 HUD 帧内通过
`surface instanceof ScalableTextSurface text` 取得整套能力。旧绘图面仍可通过 `HudSurface` 以原字号排版和绘制。

- 换行用 `text.textWidth(line, scale)`，行距用 `text.lineHeight(scale)`，绘制用 `text.text(line, x, y, argb, shadow, scale)`。三个调用传同一比例，逻辑像素坐标直接传入。字宽是排版前进量，开启阴影时由调用方给气泡边缘预留阴影空间。
- 缓存排版时，将 `text.textMetricsRevision()` 与正文、字号、可用宽度一起比较。同一绘图面的修订号在字体替换、资源重载或 GUI 缩放变化时更新。新 HUD 会话重新建立布局缓存。
- 非有限数、零和负比例统一使用原字号。75%–175% 的设置范围由映迹控制。

舟楫构建和测量回归已通过。映迹气泡接入后，游戏内联合验收覆盖窄屏、两端字号以及切换资源包后已显示回复的重新换行。
