# 🎮 Tianshu · 天枢

> A mod family that gives Minecraft its own AI ecosystem.

**NeoForge / Fabric · Minecraft 1.20.1 – 26.4**

---

## 🧩 The series

Tianshu is not a mod; it is the door into an ecosystem.

Every mod in the family owns exactly one job: one listens to you, one speaks the answer, one reaches the model, one draws the state on screen, one remembers you. They work together, and any subset of them works alone.

The goal is plain — **let real AI capability grow inside Minecraft**, and keep it in the player's hands: speech runs on your own machine, models use your own account, and other mods can keep building on top.

---

## 📦 What's in it now

| Mod | What it does |
|---|---|
| **[Ferry](../Tianshu-ferry/README.md)** 舟楫 | Base: console, keys, settings, HUD drawing, model downloads |
| **Foundry** 百工 | Local inference runtime — engines only, no models |
| **[Dubhe](../Tianshu-dubhe/README.md)** 天枢 | Conversational agent: remembers this save, decides what to say, can call tools |
| **[Intake](../Tianshu-intake/README.md)** 听澜 | Local speech recognition, Minecraft term repair, dialogue arbitration |
| **[Echo](../Tianshu-echo/README.md)** 回响 | Local speech synthesis with custom voices |
| **[Weaving](../Tianshu-weaving/README.md)** 织言 | Model channel: any OpenAI-compatible endpoint, streamed |
| **[Presence](../Tianshu-presence/README.md)** 映迹 | The orb and chat bubbles, world state and interaction context |

> Note: Dubhe's Chinese name still borrows the series name 天枢; the English name Dubhe keeps the two apart.

---

## 🌱 Where it grows

- **A new capability is a new mod.** The family keeps growing by dropping another jar into `mods/`; existing mods stay untouched.
- **Open by design.** Other mods can publish capabilities into it, and read world state and events out of it.
- **Free and open source.** Mods are LGPL-3.0 with no account; conversation costs land on whichever provider you choose.

---

## 📚 Documentation

- [Documentation index](doc/README.md) — the single entry to architecture, protocols and module docs (in Chinese)
- [Module architecture](doc/architecture/模块架构.md) — structure, dependencies, assembly and boundary gates (in Chinese)
- [Ferry](../Tianshu-ferry/README.md) — what the base provides, where it stops, what is on by default
- [中文版](README.zh-CN.md)

---

## 📄 License

Code is published under the **GNU Lesser General Public License v3.0** (LGPL-3.0), © 2026 Ero-Dragon. Full text: [LICENSE](LICENSE); the GPL-3.0 it references: [COPYING](COPYING).

Third-party models and tools under `libs/` keep their own licences, unaffected by this repository's LGPL declaration (MOSS-TTS-Nano and pocket-tts-zh-4l-onnx are Apache-2.0; llama.cpp and BGE-M3 are MIT).

---

*Let Minecraft grow its own AI ecosystem.*
