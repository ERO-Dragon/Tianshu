# 🚢 Ferry · 舟楫

> The base of the Tianshu series: it loads feature modules, hands capabilities to agents, and streams what happens in the world out.

**NeoForge / Fabric · Minecraft 1.20.1 – 26.4 · Client required, server optional**

---

## 🧩 What it is

It does no dialogue, no speech, no recognition.

It only handles the things every module needs and nobody wants to write twice: key binds, the console, settings pages, HUD drawing, model downloads, world sensing.

Installed on its own you get a console — and the console tells you "No feature modules installed". Modules bring their own pages.

---

## ✨ Why it

- **One console** — pause menu → "Tianshu Console", the single entry to every AI setting.
- **One set of keys** — `V` for voice, `H` for typing, rebindable under Options → Controls → Key Binds → "Tianshu AI"; visible even with no module installed.
- **One downloader** — models download from the settings page with pause, resume, cancel and delete; a disk check refuses the download before it fills the drive.
- **One surface** — HUD drawing, GUI gating and the position editor (drag inside to move, drag an edge or corner to resize) all come from here.
- **One world view** — player state, inventory, equipment, crosshair target and game events, summarised once for everything above.
- **Take any subset** — delete all five feature modules and it still starts.

---

## 🖥️ For server owners

| Who | What to install | What happens without it |
|---|---|---|
| **Client** | Ferry (required) | No UI, no keys, no tool panel — no Tianshu |
| **Server** | Ferry (optional) | Client features work; you only lose server-side actions and game events (degraded, not broken) |
| **Dual-side modules** | Both sides | The loader refuses the connection, so players never see a half-installed world |

Server-side actions are off by default: crafting, sorting and block interaction are available once an operator sets the conservative tier; teleport, weather, time, giving items, spawning entities and game mode are opened one by one; **running a command as a player needs operator approval every single time**.

---

## 🔌 For mod authors

Two centres, one rule: **to act, publish a tool; to know what happened, subscribe to a topic.**

- **Protocol centre** — requests are routed by capability id, events are broadcast by topic; both can queue, cancel and time out.
- **Capability centre** — modules publish tools, skills, resources, prompts and workflows; agents discover them by subscription.

Three directions:

- **Player assistance** — act on the player's behalf, **as that player**.
- **Custom entities** — give a body a kind and drive it: `marker` (an invisible position), `human` (a player-shaped body), `custom` (a body the mod declares).
- **In-game events** — observe only; events, no tools.

**Integration = one event + 11 methods.** On Fabric, swap in `TianshuIntegrationAccess.registerAssembledListener`; the rest of your code does not change.

One authorisation gate: **ownership** — a mod can only drive bodies it registered itself. What that body may do on a server follows the server's own rules; the tier only bounds how strong an action is, never who may act.

---

## ⚠️ Deliberately not

- **No sandbox** — the tier bounds what the model can touch, not what a mod can do.
- **No networking** — each feature module owns its targets and credentials; the platform only provides a shared downloader.
- **No confirmation dialogs** — risk tiers (tier + permission + toggle) replace them; a prompt on every step turns the assistant into a confirmation machine.
- **No workflows** — bridging, pillaring and tunnelling belong to the module layer; the base only ships the primitives to compose them.

---

## 📋 Versions

- **One Ferry jar per Minecraft version** (14 versions), one each for NeoForge and Fabric; feature modules are universal jars that work across versions.
- **The 1.20.1 NeoForge build actually targets Forge 47** — that was the de facto standard for 1.20.1.
- **Java follows the game**: 17 for 1.20.1 – 1.20.4, 21 for 1.20.5 – 1.21.11, 25 for 26.x.
- **Foundry's native libraries are Windows x64 only** for now; no local inference on macOS or Linux.
- Currently **0.1.x**.

---

## ❓ FAQ

**Only Ferry installed, and the console is empty?**
Correct — it provides no AI capability on its own.

**Does a server need it?**
No. Install it only when you want server-side actions and game events.

**The server has Ferry, but players still have no AI?**
All AI work runs and is configured on the client; the server copy only provides the execution point and the event source.

**Key conflict?**
Rebind under the "Tianshu AI" category; conflicts are highlighted in red.

**Do I reinstall everything for a new game version?**
No — swap the Ferry jar only.

---

## 📚 Documentation

- [Protocol centre](doc/核心/协议中心.md) — requests, events, queues, cancellation and timeouts
- [Module host](doc/核心/模块宿主.md) — assembly, lifecycle and default semantics
- [Agent capability centre](doc/核心/智能体能力中心.md) — tools, skills, resources, prompts and workflows
- [Player assistance](doc/功能/玩家辅助.md) · [Custom entities](doc/功能/自定义实体.md) · [In-game events](doc/功能/游戏内事件.md)
- [Multi-loader and multi-version](doc/工程/多加载器与多版本.md) — version lines, capability matrix and gates
- [中文版](README.zh-CN.md)

---

## 📄 License

LGPL-3.0, © 2026 Ero-Dragon. Ferry bundles no models and no third-party inference runtime — Foundry provides the runtime, each feature module downloads its own models, and every upstream keeps its own licence.

---

*"假舟楫者，非能水也，而绝江河。"* — Xunzi, *Encouraging Learning*

*He who borrows a boat and oars is no swimmer, yet he crosses the river.*
