# Intake · 听澜

> Hold `V`, speak, let go — and get a clean transcript back.

**NeoForge / Fabric · Minecraft 1.20.1 – 26.4 · Client only**

---

## 🧩 What it is

The speech input module of the Tianshu series.

It does three things: **hears** what you say, **repairs** the Minecraft terms it misheard, and **decides** whose turn this is.

It writes no answers and speaks none — the answer belongs to Tianshu, the voice to Echo.

---

## ✨ Why it

- **Recognition stays local** — one model download, then no network at all.
- **It understands Minecraft** — English names resolve through registry aliases, so "put the DIAMOND sword in the chest" lands on `diamond_sword` and `chest`; the pinyin-driven rewrite that turns `项目们` into `橡木门` is specific to Chinese input.
- **A tap means stop** — press for under 250 ms and let go: the recording is dropped, no text is produced, and any answer being spoken is interrupted.
- **It knows what you are pointing at** — crosshair, held item, equipment, sneaking and interaction state freeze the moment you speak; context outranks wake words.
- **Ownership is visible** — the pre-winner's badge and lease ring sit on Presence's HUD, so you see the handoff before you talk.
- **Many candidates, one owner** — priority and stable order pick the winner; with no claim the default participant takes it, and that can be set to "Nobody".

---

## 🎙️ Models

| Model | Languages | Size | Notes |
|---|---|---|---|
| **SenseVoice ZH/EN/JA/KO/YUE Int8** | ZH EN JA KO YUE | 226 MB | Recommended; whole-utterance, best for push-to-talk |
| **Zipformer Multilingual Int8** | ZH EN JA ID RU TH VI AR | 324 MB | The only streaming model, built for continuous input |
| **Whisper Turbo Multilingual** | ZH EN JA KO FR DE RU ES | 1.25 GB | Widest coverage, heaviest on CPU |

Download from the settings page with pause, resume, cancel and delete, resumable across restarts; offline once installed.

---

## 🚀 Getting started

1. Install Intake (universal jar) plus the three prerequisites: **Ferry, Foundry, Presence**.
2. Download a model: pause menu → "Tianshu Console" → Intake → "ASR Model Catalog" on the right.
3. Talk: hold `V`; the orb enters its listening shape; release when done.

Rebind under Options → Controls → Key Binds → "Tianshu AI".

---

## ⚙️ Settings

Pause menu → "Tianshu Console" → "Intake"; config lives in `config/Tianshu/module/intake.properties`.

| Setting | What it does | Default |
|---|---|---|
| Enable ASR | Master switch | On |
| ASR model | The recognition model in use | None |
| Microphone | Input device | System default |
| Low-frequency noise filter | Removes low-end rumble | On |
| Default owner on no match | Fallback with no claim and no lease; can be "Nobody" | Tianshu |
| Preview | Record a clip, show the transcript, keep it out of the conversation | — |

---

## 🧭 Who owns the turn

One three-stage comparison per turn: **context conditions** (crosshair, held item, sneaking) outrank **wake words**, then priority applies, then stable order breaks ties.

With no hard claim, the previous owner keeps the turn while its lease holds (Tianshu uses 10 seconds), otherwise the default participant takes it.

If the default participant was set to a mod that is no longer registered, **nobody** answers — no silent substitution.

---

## ❓ FAQ

**Nothing happens when I press V.**
Check Intake is enabled and a model is downloaded; a fresh download only takes effect after you re-enter the world or refresh the page.

**The transcript is wrong.**
The pinyin index builds asynchronously after you enter the world; input in the first few seconds skips proper-noun repair.

**It says no audio was captured.**
Check the selected microphone and whether another program holds it; Preview tests the input path on its own.

**Can it listen continuously?**
Not yet — push-to-talk only; continuous input and adaptive VAD are not enabled.

---

## 🔌 For mod authors

A mod can register a `DialogueParticipant` and declare wake words, crosshair targets, held items, equipment or interaction state, joining the same arbitration; the turn is delivered only to the winner. Contract: [IA participant guide](tianshu-intake/doc/ia/IA_外部模组仲裁接入说明.md).

---

## 📄 License

LGPL-3.0, © 2026 Ero-Dragon. The speech runtime comes from sherpa-onnx (k2-fsa), SenseVoice (FunAudioLLM), Whisper (OpenAI) and ONNX Runtime (Microsoft); the pinyin index uses pinyin4j. Models download on demand from Hugging Face and are not redistributed in the jar.

---

*Say what you mean — Intake takes it from there.*
