# 内置参考音来源记录

`src/main/resources/com/rheinmetal/tianshu/echo/voices/` 下的 WAV 是随模组分发的参考音色（克隆源）。文件按语言编号，**不体现具体音色名**；本文件只作制作记录，随 `doc/` 保留，不进 jar。

两份 `reference-zh.txt` / `reference-en.txt` 是录制时的台词。

| 资源 | 来源 |
|---|---|
| `voice-zh-01.wav` | 东北官话女声 |
| `voice-zh-02.wav` | 陕西官话女声 |
| `voice-zh-03.wav` | 普通话女声（中文 Pocket 的默认参考音） |
| `voice-zh-04.wav` | 普通话女声 |
| `voice-zh-05.wav` | 普通话男声 |
| `voice-zh-06.wav` | 普通话男声 |
| `voice-zh-07.wav` | 普通话男声 |
| `voice-zh-08.wav` | 普通话男声 |
| `voice-en-01.wav` | 英式男声 |
| `voice-en-02.wav` | 英式女声 |
| `voice-en-03.wav` | 美式男声 |
| `voice-en-04.wav` | 美式女声 |
| `voice-en-05.wav` | 美式女声 |
| `voice-en-06.wav` | 美式女声 |
| `voice-en-07.wav` | 美式男声 |
| `voice-en-08.wav` | 美式女声 |

## 已知限制

这 16 段音频是用云端语音服务（Edge 朗读端点，音色与 Azure 预置神经音色同源）生成的。该端点是未公开的浏览器内部服务，微软没有公开授予「随产品分发」或「作为克隆源复现其声音身份」的权利；Azure 付费层的输出使用授权只覆盖音频本身，不覆盖音色身份。当前的处理是**去品牌化命名**以降低识别度，不是授权结论——若将来需要彻底合规，替换为自录或 Apache-2.0 许可模型（MOSS）生成的参考音即可，目录只需改 `bundledVoiceSample` 一行并替换资源。