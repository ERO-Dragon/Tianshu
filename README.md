# 🌌 Dubhe · 天枢

> The one that makes the call: it remembers this save, and it remembers what you just did.

**NeoForge / Fabric · Minecraft 1.20.1 – 26.4 · Client only · 0.1.x**

---

## 🧩 What it is

The conversational agent of the Tianshu series.

Every turn it does four things: folds whatever the world just did into memory, recalls the relevant memories, looks at where you are and how you are doing, and hands the whole picture to Weaving as one question — then writes the answer into history and passes it to Presence to show and Echo to speak.

It is not a command line and not a search box: you talk, it answers, like a person. It also has **no body** — it will not mine, place blocks or attack for you; what it can do is bounded by Ferry's capabilities and tiers.

> The Chinese name still borrows the series name, 天枢; in English this module is Dubhe. It is 0.1.x — events and skills are still being completed, and everything below is what works today.

---

## ✨ Why it

- **It remembers this save** — recent turns, compressed summaries, extracted facts, and preferences you stated outright; preferences follow the player across saves.
- **It knows the moment** — dimension, biome, weather, health, hunger, experience, inventory, equipment, potion effects, what your crosshair is on.
- **It reacts to the world** — twenty-eight event kinds, from a rare find to a health scare, spoken only when worth it; quiet by default.
- **It does not rush to speak** — events worth deferring wait a minute or two and merge into one voluntary turn instead of interrupting you on the spot.
- **Answers when it can** — installed books first, then the Minecraft Wiki in your language; with no reliable source it says so.
- **It can act** — through Ferry's tools and skills, read-only by default; a higher tier asks you once before doing anything real.

---

## 🧠 Memory

- **Stored**: recent turns (within the keep window), block summaries, extracted facts with importance, preferences you stated.
- **Location**: under `config/Tianshu/module/dubhe/cache/` — `worlds/<worldId>/` and `players/<playerId>/preferences.jsonl`.
- **Separation**: memory per save; preferences per player UUID across saves.
- **Growth**: older material is compressed into summaries at a window-relative watermark, so a long save does not become an endless transcript.
- **Clearing**: no in-game button yet — quit, then delete `worlds/<worldId>/` (and `players/<playerId>/` for preferences).

---

## 📅 World events

**28 kinds** in three rarity tiers (rare 6 / normal 10 / frequent 12), each mapping to one of five dispositions: **speak now**, **speak later**, **record only**, **fold into the next reply**, **drop**.

A kind that repeats quickly is demoted automatically (3 hits in 30 s drops one tier, 6 drops two), so nothing turns into spam.

The only player-facing switch today is "Allow interruption"; per-kind controls are not in the settings page yet.

---

## 🛠️ Skills

| Skill | What it does |
|---|---|
| **task** | For "turn this pile into that" requests it prefers one ready-made combined tool over five atomic calls, and confirms read-only first when unsure |
| **search** | Installed mod books first (Patchouli, read straight from the jar), then the wiki; if neither has it, it says so honestly |
| **diplomacy** | Discovers, describes, submits and tracks tasks offered by other mods — it relays and follows up, it does not do their work |

The default autonomy is **read-only**; the first time a higher tier is needed it asks once. Tools that require an operator are invisible to it.

---

## ⚙️ Settings

Pause menu → "Tianshu Console" → "Dubhe"; the right column is the activity log plus the retry ledger (retry / ignore).

| Setting | What it does | Default |
|---|---|---|
| Enabled | Master switch | On |
| Speech reply | Speak answers through Echo | On |
| Reply in chat | Also write answers into the chat box | Off |
| Player bubble / partner bubble | Show the conversation in Presence's area | On |
| Allow interruption | A new answer may cut off the one being spoken | On |
| Text input | `H` opens the input bar | On |
| Autonomy | How far tools may go | Read-only |

Persona and prompts live under `config/Tianshu/module/dubhe/cache/shared/prompts/` and can be overridden per save.

---

## ❓ FAQ

**It says nothing / gives no answer.**
Check in order: Weaving's key and model, Echo's selected model, "Speech reply" on the Dubhe page, and whether Presence's HUD is on.

**It is very quiet.**
That is the default; it speaks only when it is worth it, and there is no verbosity control yet.

**It remembered something wrong / too much.**
Delete `worlds/<worldId>/` and re-enter; preferences live separately under `players/<playerId>/`.

**It always says it cannot find the answer.**
Chinese mod coverage is thin: with a book installed it uses that first; without a book or a wiki entry it will not invent one.

**Does it know my coordinates?**
No. Coordinates are not among the world facts it can read.

**Can it do things for me?**
It can do what Ferry publishes, within the autonomy tier and permissions. It has no body: it will not mine, place blocks or attack for you.

---

## 🔌 For mod authors

- `DUBHE.EVENT_INPUT` — have Dubhe announce something with three fields (kind, behaviour, text); it normalizes to NFC, strips angle brackets and truncates to 120 characters.
- `DUBHE.CONTEXT_INPUT` — feed context into the next turn without calling a model, occupying a session or going through arbitration.

Dubhe publishes **no callable capability of its own** — it consumes capabilities, it does not provide them.

---

## 📚 Documentation

- [Dubhe docs index](tianshu-dubhe/doc/Dubhe_文档索引.md)
- [Runtime architecture](tianshu-dubhe/doc/Dubhe_运行架构.md) · [Context assembly](tianshu-dubhe/doc/Dubhe_上下文编排.md)
- [Memory strategy](tianshu-dubhe/doc/Dubhe_记忆策略.md) · [Event system](tianshu-dubhe/doc/Dubhe_事件系统.md)
- [Agent and skills](tianshu-dubhe/doc/Dubhe_Agent与技能.md) · [Search](tianshu-dubhe/doc/Dubhe_搜索.md) · [External interfaces](tianshu-dubhe/doc/Dubhe_对外接口.md)

---

## 📄 License

LGPL-3.0, © 2026 Ero-Dragon.

---

*It remembers. It answers.*
