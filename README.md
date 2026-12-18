# 🔊 Echo · 回响

> Text becomes speech on your own machine; once a model is downloaded, it keeps talking with no network.

**NeoForge / Fabric · Minecraft 1.20.1 – 26.4 · Client only**

---

## 🧩 What it is

The speech synthesis module of the Tianshu series.

Any mod can hand it text; Echo synthesizes locally and plays it — or returns the audio so the caller decides how and when to play it.

It invents no content: what to say belongs to the caller. Echo is responsible for saying it naturally, promptly, and in a way that can be interrupted. The default backend is a local model; the cloud backend is optional and off by default.

---

## ✨ Why it

- **Speaks offline** — download once, then synthesis stays on this machine and needs no network.
- **A voice for your machine** — from 203 MB to 1.4 GB: the lightest starts almost instantly, the largest covers nine languages.
- **Custom voices** — drop in a reference WAV and it speaks with that voice; single-clip conditioning, nothing trained.
- **Speaks while writing** — text is synthesized as it arrives and playback starts with the first sentence.
- **Interrupts and queues** — drop when busy, queue, insert after the document, insert after the current sentence, cut the current sentence, cut the whole document.
- **Audio only, if you prefer** — `TTS_SYNTHESIZE` delivers complete PCM for the caller to play.
- **One voice library per caller** — each caller manages its own voices; model choice is a host-level setting.

---

## 🎙️ Models

| Model | Languages | Size | Notes |
|---|---|---|---|
| **ZONOS3 Mini (int4)** | ZH EN JA KO FR DE ES IT PT | 1.4 GB | The most capable and best sounding; longest to load |
| **PocketTTS ZH 6L** | Chinese | 233 MB | Best value; fastest to speak |
| **PocketTTS EN (int8)** | English | 203 MB | Lightest; English only |
| **MOSS-TTS Nano 100M** | ZH / EN | 764 MB | Good sound, heavier on CPU |
| **MeloTTS zh/en** | ZH / EN | 231 MB | One model for both languages; no custom voices |

With no strong preference: PocketTTS ZH 6L for Chinese (least trouble), ZONOS3 Mini for mixed languages or the best sound.

Download from the settings page with pause, resume, cancel, delete and ranged resume; a disk check (`size × 1.2`) refuses the download before it fills the drive.

---

## 🎨 Custom voices

The settings page labels this "Cloned Voice"; it is single-clip reference conditioning — nothing is trained, and the sample does not have to be your own voice.

- Entry point: "Add WAV Voice" picks a file; or drop files straight into `config/Tianshu/module/echo/voices/` (`.wav`, `.mp3`, `.flac`).
- Requirements: **at least 1 second, at most 60 seconds**, file up to 64 MiB; any channel count (mixed to mono), no required sample rate.
- A silent or near-silent clip is flagged — use a clearer recording.
- **MeloTTS cannot use custom voices.** A voice that is named but missing fails the request; Echo never quietly substitutes another.

---

## 🚀 Getting started

1. Install Echo (universal jar) plus **Ferry and Foundry**; Presence is optional.
2. Download a model: pause menu → "Tianshu Console" → Echo → "TTS Model Catalog" on the right, start with PocketTTS ZH 6L (233 MB).
3. Pick a voice: select it under "Playback Model"; pick a WAV under "Cloned Voice" if you want a different sound. Enter a world once and the next answer uses it.

With nothing selected, the runtime just shows "Waiting to load the speech model".

---

## ⚙️ Settings

Pause menu → "Tianshu Console" → "Echo"; config at `config/Tianshu/module/echo/echo.properties`, with per-model speed and voice in `model-settings.json` next to the model.

| Setting | What it does | Default |
|---|---|---|
| Enabled | Master switch for speech | On |
| Playback model | Which TTS model to use | None |
| Custom voice | Reference voice for the current model | None |
| Speed | UI slider 0.5–2.0 (stored range 0.1–5.0) | 1.0 |
| Preview text | The sentence the Preview button speaks | Built-in sample |
| Backend | Local / cloud | Local |

Echo does not control volume — volume follows the game and the system.

---

## 🔉 Playback behaviour

- **It speaks the way it is called**: a whole document is played as a document, sentences come out sentence by sentence, raw fragments are buffered into sentences — the caller picks the mode, and Echo adds no switch of its own.
- **Quick to speak**: once the model is in memory the first audio arrives almost immediately; large models take a few seconds to load the first time (ZONOS3 about 2–3 s), then they are just as fast.
- **Leaving the world stops everything**: sessions, synthesis and playback end; the runtime is rebuilt on re-entry.
- **The cloud backend is optional, not an upgrade**: Edge Read Aloud is off by default and needs no key, with 晓晓 / 晓伊 / 云希 / 云健 for Chinese and Aria / Guy for English. It speaks an unofficial endpoint, is slower, and may break; when it cannot connect it says so instead of silently falling back.

---

## ❓ FAQ

**It keeps saying "Waiting to load the speech model".**
No model is selected. Choose a downloaded one under "Playback Model" and save.

**Nothing comes out.**
Check the model is downloaded, "Speech reply" is enabled on the Dubhe page, and no other mod holds the audio channel.

**"The selected model cannot read this language."**
A Chinese-only model given English fails. Use MOSS, MeloTTS or ZONOS3.

**Can I record my own voice?**
There is no recorder — only files. Prepare 1–60 seconds of clean speech and import it with "Add WAV Voice".

**Is the cloud faster?**
No. It is off by default and slower; it is an emergency path for machines with no local model.

---

## 🔌 For mod authors

- `TTS_SPEAK` — synthesize and play, three input modes × six placements.
- `TTS_SYNTHESIZE` — synthesize only, delivering complete PCM16 that the caller ACKs and then plays.
- `TTS_CONTROL` — stop, reload the model, manage voices.
- `TTS.PLAYBACK` / `TTS_REQUEST_STATUS` — playback state and per-request state.

Voices belong to the caller; model choice is a host-level setting. Full contract: [TTS protocol guide](tianshu-echo/doc/TTS_协议中心使用文档.md).

---

## 📚 Documentation

- [TTS architecture](tianshu-echo/doc/TTS_模块架构说明.md)
- [TTS protocol guide](tianshu-echo/doc/TTS_协议中心使用文档.md)
- [ZONOS3 backend and voice panel](tianshu-echo/doc/TTS_ZONOS3_后端与音色面板设计.md)
- [Low-overhead model survey](tianshu-echo/doc/TTS_低开销模型选型调研.md)
- [Sample voice provenance](tianshu-echo/doc/voice-samples/provenance.md)

---

## 📄 License

LGPL-3.0, © 2026 Ero-Dragon. Voice models come from public projects and download on demand from Hugging Face, each owned by its authors: PocketTTS (Kyutai, CC BY 4.0; English weights converted with KevinAHM's exporter), MeloTTS (MIT), MOSS-TTS (OpenMOSS, Apache-2.0), ZONOS3 and PocketTTS ZH (RheinMetal ONNX exports). Runtime: sherpa-onnx (k2-fsa) and ONNX Runtime (Microsoft, via Foundry); JLayer ships in the jar and is used only to decode cloud MP3.

The bundled sample voices are Edge-generated and exist for out-of-the-box preview only; use your own recordings for anything published.

---

*Words in, voice out.*
