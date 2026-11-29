# 映迹 HUD 预览（浏览器版）

模块文档入口见 [Presence 文档索引](../../../../Tianshu/doc/function/presence/Presence_文档索引.md)。

不用启动游戏，直接在网页里切换映迹的主状态、预设、图标尺寸与伙伴标记，观察图标、状态文字和整个 HUD 的变化。

双击 `index.html` 即可打开（`file://` 下也能运行，不需要起服务器）。

修改预览后，如果本地 Node.js 能加载 `playwright` 且已安装对应的 Chromium，可在本目录运行 `node check-preview.cjs`。这个独立检查会从本地文件打开页面，验证三套着色器的像素输出、状态读数、布局和伙伴标记。

## 这个工具从哪里取数

- **模型块与着色器块是生成出来的**：`index.html` 里的 `<script id="presence-hud-model">` 和四个 `<script id="shader-…">`
  由 `HudPreviewAssetExporter` 从 `tianshu-presence` 的真实源码生成——
  状态参数（`PresenceHudVisualParameters`）、状态映射、布局常量、过渡时长、渲染器颜色/透明度/限流常量、
  中英文款式名、七条状态文案与三份打包后的 `.fsh` 原文。在工作区的 `Tianshu-adapter` 目录重新生成：

  ```powershell
  .\gradlew.bat :tianshu-presence:exportHudPreviewAssets
  ```

- `PresenceHudPreviewAssetTest` 会比对页面里的生成块与源码；改了 HUD 却忘了重新生成时，`check` 会失败而不是让页面悄悄过期。

- **手写部分是渲染过程本身**：`renderer.js` 只保留示意背景、状态文字面板和伙伴标记（它本来就是贴图 + 租约环）；
  图标完全由 `.fsh` 绘制。`app.js` 复刻 `PresenceHudVisualTransition` 的状态过渡 / loading 交接时长与
  `PresencePartnerIconRenderer` 的入退场、租约环。游戏使用距离场绘制抗锯齿圆弧，预览使用 Canvas 圆弧；两者共享环半径、笔画宽度和租约进度。

千相在同一个片元程序中绘制六种独立状态，并复用六点加载函数。选择千相后可打开自动轮播，也可用 `?preset=PRESET_THREE&primary=LOADING` 从加载开始观察。千相的状态权重随过渡连续插值，详情可用「复制当前状态」查看。

琉光使用透明球壳和六点加载动画。用 `?preset=PRESET_FOUR&primary=IDLE` 从安静的内球开始，可依次观察聆听时的泡膜起伏、思考时沿光幕向两侧流动的极光，以及回复时向一侧流动的光带。

弦歌用三层独立的彩色光带组成横向声波。聆听时展开，思考时交织，回复时波峰向前传递；动效由产品状态和渲染时钟驱动。可用 `?preset=PRESET_FIVE&primary=LISTENING` 打开。预览默认选择琉光，旧版链接中的 `PRESET_ONE` 对应琉光，`PRESET_TWO` 对应弦歌。

## 对照关系

| 页面 | Java |
|---|---|
| 主状态（含正在听）/ 后台标记 | `PresenceActivitySnapshot`（`primaryState` / `backgroundTask`） |
| 状态参数 | `PresenceHudVisualParameters.forState` |
| 中心点与尺寸 | `PresenceHudLayout.resolve`（默认锚点在经验条上方） |
| 状态 / loading 过渡 | `PresenceHudVisualTransition` |
| 图标层 | `PresenceIconElementRenderer` 的 quad + `presence_preset_*.fsh`（预设、加载、后台小点同一个片元程序） |
| 状态文字 | `PresenceDisplayPolicy` + `PresenceStatusTextElementRenderer` |
| 伙伴标记 | `PresencePartnerSnapshot` 的租约 + `PresencePartnerIconRenderer` 的环/摆动/入退场 |
| 着色器 | `assets/tianshu_presence/shaders/core/*`（原文，页面只补 `#version 300 es` 与 precision） |

## 页面怎么用

- **主状态**：IDLE / LISTENING / LOADING / THINKING / RESPONDING / ERROR / RECONNECTING。普通切换为 480 ms，加载交接为 900 ms。
- 伙伴徽标只在空闲、聆听、思考和回复时显示。进入加载、错误或重连即隐藏，租约按原截止时间推进。
- **尺寸**：16–96 px。此前的 64 px 上限已放宽；状态越大的球越需要足够像素，调 shader 时建议先在 64–96 px 看。
- 三种款式均在一个片元程序内完成常态、加载和交接。
- **加载交接**：`Morph` 从 0 到 1 时，当前款式先收成中心点，再展开为六点；退出加载时反向播放。
- **禁用着色器层**会隐藏主图标，可用来预览游戏内着色器缺失或编译失败时的画面。
- **暂停 / 倍率**：把过渡放慢或冻住，便于检查中间帧。
- **缩放**：围绕图标中心放大显示（100%–300%），逻辑像素与布局不变；放大是显示层缩放，着色器细节会略软，
  要看 1:1 就切回 100%。
- 勾选「伙伴标记」后，伙伴图标以左上角徽标显示，租约环沿徽标边缘绘制，shader 轻微右移并保留原尺寸的 88%。「租约结束后保留默认伙伴」可用于查看常驻布局；关闭伙伴标记后 shader 回到中央。
- 右侧读数给出布局、参数、过渡进度、伙伴环、着色器编译状态；「复制当前状态」输出一段可直接贴进 issue 的 JSON。

## 深链

页面支持用查询参数复现一个画面，便于截图与对照：

```
index.html?primary=LISTENING&preset=PRESET_FIVE&size=64&zoom=1.5&paused=1&t=1.5
```

可用参数：`primary`、`preset`、`size`、`posx`/`posy`（配合 `anchor=0` 自定义）、`lang`、`screen`、`zoom`、
`primary=LISTENING`（旧参数 `listening=1` 仍兼容）、`background`、`hud`/`icon`/`text`/`shader`（`0` 关闭）、`partner`、`pinned`、`partnericon`、`lease`、`paused`、`t`、`speed`、`cycle`。

## 不精确的地方（有意为之）

- 字体使用浏览器字体，不是 Minecraft 的位图字体，所以状态面板宽度会差几个像素；布局坐标不受影响。
- 背景、热键栏、经验条、血量/饥饿与聊天是示意画面，只为了让图标处在接近游戏的构图里。
- 伙伴图标是占位图形（星形/月牙/音符/气泡），没有加载真实资源包贴图。
- 这是开发工具，不参与 mod 打包；`tianshu-presence` 的 jar 里没有它。
