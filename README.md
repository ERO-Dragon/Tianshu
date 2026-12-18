# 🔮 Presence · 映迹

> The orb on your screen: what every module is doing, at a glance.

**NeoForge / Fabric · Minecraft 1.20.1 – 26.4 · Client only**

---

## 🧩 What it is

The HUD and context module of the Tianshu series.

It does three things: **draws state** — listening, thinking, responding, loading, reconnecting, error, one orb morphing through all of them; **draws the conversation** — player and partner bubbles rising on the right; **feeds context** — world state turned into facts other modules can query.

It is a **leaf module**: it depends on no feature module and decides nothing for them. Ownership is written by the arbiter; Presence only renders it.

Installed alone you get an idle orb and nothing else — it publishes no activities of its own.

---

## ✨ Why it

- **See what it is doing at a glance** — seven states, each with its own shape; normal morphs take 480 ms, and entering or leaving loading hands over through the centre dot and six-dot cluster over 900 ms.
- **Ownership is visible** — the pre-winner's or current owner's badge sits at the icon's upper left with a lease ring, so the handoff happens before you speak.
- **The conversation stays on the right** — player and partner lines get their own bubbles, entering in 200 ms; long text stays inside the bubble.
- **Background work never steals the lead** — it blinks a small white dot at the lower right.
- **Three styles** — Shifting Forms, Aurora Glass and Singing Strings, each covering every state.
- **World state and events** — answered per field group; events of one second aggregate into a single counted record.

---

## 🎨 The seven states

| State | Meaning |
|---|---|
| **Listening** | Recording, until the repaired transcript returns |
| **Thinking** | The request was accepted, no visible output yet |
| **Responding** | Output or speech is in progress |
| **Loading** | A model or service is actually starting (module keys are gated meanwhile) |
| **Reconnecting** | A channel is backing off; it ends by itself on recovery |
| **Error** | The capability is definitively unavailable and needs the player |
| **Idle** | No valid primary activity |

With several activities at once a fixed priority picks one: listening > responding > thinking > error > reconnecting > loading > idle.

---

## ⚙️ Settings

Pause menu → "Tianshu Console" → "Presence"; config at `config/Tianshu/module/presence.properties`, or press "Open Position Editor" and drag.

| Setting | Key | Range / default |
|---|---|---|
| Enable Presence HUD | `hud.enabled` | On |
| Show animated icon | `hud.icon.enabled` | On |
| Show message area | `hud.reply.enabled` | On |
| Icon style | `hud.icon.preset` | Shifting Forms / Aurora Glass / Singing Strings |
| Icon size | `hud.icon.size` | 16–96 px, default 28, always square |
| Icon position | `hud.icon.x` / `hud.icon.y` | 0–1; `y = -1` means the default anchor above the XP bar |
| Bubble opacity | `hud.reply.opacity` | 0–100, default 65 |
| Bubble hold time | `hud.reply.hold` | 2–30 s, default 6 |

The position editor needs the HUD on and at least the icon or the message area enabled; changes apply on Save, and Esc discards them.

---

## ❓ FAQ

**There is an orb but no text.**
By design. The HUD shows no readouts at all; shape carries the state and details go through the protocol.

**The orb disappeared.**
It is shader-drawn with **no Java fallback**: a resource pack or modpack that removes the programs under `assets/tianshu_presence/shaders/` makes it disappear silently. Check the log for shader compile errors and restore the assets.

**Other players cannot see my orb.**
Presence is client-only; state is drawn on your screen only, and a server does not need it.

**Where is "Open Position Editor"?**
Turn the HUD on first, then enable the icon or the message area.

**I edited the config and nothing changed.**
The path is `config/Tianshu/module/presence.properties` (not `module.presence.properties`); re-enter the world afterwards.

---

## 🔌 For mod authors

- `PRESENCE.ACTIVITY` — declare what a module is doing and when it ends; one module may expose several tasks.
- `PRESENCE.QUERY_CONTEXT` — request a world snapshot per field group: interaction, status, inventory, equipment, effects, environment.
- `PRESENCE.WORLD_EVENT` — publish game events; Presence aggregates them into per-second counted records.
- `PRESENCE.PARTNER` — written by the arbiter; Presence only renders the badge and lease ring.

Queries are capped at 8 per tick with one shared world capture; the activity table is recomputed only on change, and the render thread never scans it.

---

## 📚 Documentation

- [Presence docs index](tianshu-presence/doc/Presence_文档索引.md)
- [Module design](tianshu-presence/doc/Presence_游戏内反馈与交互上下文模块设计.md)
- [Product activity protocol](tianshu-presence/doc/Presence_产品活动协议使用文档.md)
- [HUD browser preview](tianshu-presence/tools/hud-preview/README.md)

---

## 📄 License

LGPL-3.0, © 2026 Ero-Dragon. It bundles no third-party runtime or models.

---

*Visible — therefore present.*
