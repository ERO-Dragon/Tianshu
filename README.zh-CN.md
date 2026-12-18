# 🎮 天枢 · Tianshu

> 一个给 Minecraft 搭 AI 生态的模组系列。

**NeoForge / Fabric · Minecraft 1.20.1 – 26.4**

---

## 🧩 这个系列

天枢不是一个模组，而是一片生态的入口。

系列里的每个模组各管一件事：有的听你说话，有的把回答念出来，有的接大模型，有的把状态画在屏幕上，有的负责记得你。它们能一起用，也能只用其中几个。

我们做这个系列的目标很明确——**让 Minecraft 里长出真正的 AI 能力**，而且是玩家自己掌控的那种：语音跑在本机，模型用你自己的账号，能力由其它模组继续往上接。

---

## 📦 系列里现在有什么

| 模组 | 它做什么 |
|---|---|
| **[舟楫](../Tianshu-ferry/README.zh-CN.md)** Ferry | 基座：控制台、按键、设置、HUD 绘制、模型下载 |
| **百工** Foundry | 本机推理运行时——只给引擎，不带模型 |
| **[天枢](../Tianshu-dubhe/README.zh-CN.md)** Dubhe | 对话智能体：记得这个存档、判断该说什么，也能调用工具办事 |
| **[听澜](../Tianshu-intake/README.zh-CN.md)** Intake | 本机语音识别、Minecraft 专有词修复、对话仲裁 |
| **[回响](../Tianshu-echo/README.zh-CN.md)** Echo | 本机语音合成，支持自定义音色 |
| **[织言](../Tianshu-weaving/README.zh-CN.md)** Weaving | 大模型通道：任意 OpenAI 兼容端点，流式返回 |
| **[映迹](../Tianshu-presence/README.zh-CN.md)** Presence | 屏幕上的球与对话气泡，世界状态与交互上下文 |

> 注：Dubhe 的中文名暂时沿用了系列名「天枢」，英文名 Dubhe 用来区分。

---

## 🌱 生态往哪长

- **加能力 = 加模组。** 系列会继续长，新东西是往 `mods/` 里再加一个 jar，已有模组不动。
- **对外开。** 其它模组可以把自己的能力发布进来，也可以把世界状态与事件读走；能力不止我们自己做。
- **免费开源。** 模组以 LGPL-3.0 发布，没有账号；对话产生的费用在你自己选的服务商那头。

---

## 📚 文档

- [文档索引](doc/README.md) — 架构、协议与各功能模块的唯一入口
- [模块架构](doc/architecture/模块架构.md) — 结构、依赖、装配与边界门禁
- [舟楫说明](../Tianshu-ferry/README.zh-CN.md) — 基座提供什么、边界在哪、默认开关
- [English version](README.md)

---

## 📄 许可

代码以 **GNU 宽通用公共许可证第 3 版（LGPL-3.0）** 发布，© 2026 Ero-Dragon。全文见 [LICENSE](LICENSE)，其中援引的 GPL-3.0 见 [COPYING](COPYING)。

`libs/` 下的第三方模型与工具保留各自许可，不因本仓库的 LGPL 声明而改变（MOSS-TTS-Nano、pocket-tts-zh-4l-onnx 为 Apache-2.0；llama.cpp、BGE-M3 为 MIT）。

---

*让 Minecraft 长出它自己的 AI 生态。*
