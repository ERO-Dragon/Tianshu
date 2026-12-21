# 🚢 Ferry · 舟楫

The base of the Tianshu series.

NeoForge / Fabric · Minecraft 1.20.1 – 26.4

## 🧩 What it is

It provides the concrete base capabilities.

It only handles the things every module needs and everybody would otherwise rebuild: keys, the console, settings pages, HUD drawing, model downloads, world sensing.

Installed on its own you get a console — and the console tells you "No feature modules installed". Once modules are installed, their settings pages appear.

---

## ✨ Why it

- **One console** — pause menu → "Tianshu Console", where every module in the Tianshu series is configured.
- **One downloader** — general model downloading; models are fetched from the settings page with pause, resume, cancel and delete.
- **One surface** — HUD drawing, GUI gating and the position editor (drag inside to move, drag an edge or corner to resize) all come from here.
- **One world view** — world information: player state, inventory, equipment, crosshair target and game events, summarised once for the layers above.

---

## 🖥️ For server owners

| Who | What to install | What happens without it |
|---|---|---|
| **Client** | Ferry (required) | No UI, no keys, no tool panel — no Tianshu |
| **Server** | Ferry (optional) | Client features work as usual; you only lose server-side actions and in-game events — degraded, not broken |

Server-side actions are off by default: low-risk ones such as crafting, sorting and block interaction become available once an operator sets the conservative tier; teleport, weather, time, giving items, spawning entities and game mode are opened one by one; running a command as a player needs operator approval every time.

---

## 🔌 For mod authors

It contains two centres.

- **Protocol centre** — the module-level centre: requests are routed by capability id, events are broadcast by topic, with queueing, cancellation and timeouts.
- **Capability centre** — the AI capability centre: modules publish tools, skills, resources, prompts and workflows, and agents discover and call them by subscription.

Three directions:

- **Player assistance** — act on the player's behalf, as that player.
- **Custom entities** — give a body a kind and drive it.
- **In-game events** — observe and produce events; no tools.

---

## ⚠️ Deliberately not

- **No sandbox** — the tier bounds what the model can touch, not what a mod can do.
- **No networking** — each feature module owns its targets and credentials; the platform only provides a shared downloader.
- **No confirmation dialogs** — risk tiers (tier + permission + toggle) replace them; a prompt on every step turns the assistant into a confirmation machine.
- **No workflows** — bridging, pillaring and tunnelling belong to the module layer; the base only ships the basic atomic capabilities.

---

## 📋 Versions

- **One Ferry jar per Minecraft version** (14 versions), one each for NeoForge and Fabric; feature modules are universal jars that work across versions.

---

## 📄 License

LGPL-3.0, © 2026 Ero-Dragon.
Ferry bundles no models and no third-party inference runtime — Foundry provides those, each feature module downloads its own models, and every upstream keeps its own licence.

---

*"假舟楫者，非能水也，而绝江河。"* — Xunzi, *Encouraging Learning*

*He who borrows a boat and oars is no swimmer, yet he crosses the river.*
