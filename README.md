# 🧵 Weaving · 织言

> "Talking to a large model" as one shared channel: your own endpoint, your own key.

**NeoForge / Fabric · Minecraft 1.20.1 – 26.4 · Client only**

---

## 🧩 What it is

The model channel of the Tianshu series.

It carries a caller's messages to a large model and sends the answer back while it is still being generated; alongside that, an optional local embedding lane keeps retrieval on the same machine.

It manages no memory and decides no content — prompt assembly, search-result injection, persona, dialogue ownership are the caller's business. For players, it is **the one page where a key goes in**.

---

## ✨ Why it

- **Your own model** — ten built-in providers, plus any OpenAI-compatible base URL; switching is a settings change.
- **Streaming** — chunks batched in 25 ms windows, delivered strictly in order, rendered as they arrive.
- **Cancel keeps the text** — cancelling mid-answer ends the turn and keeps what was already produced.
- **Retrieval can stay entirely local** — the optional BGE-M3 computes vectors and runs hybrid search here, offline once downloaded.
- **Separate libraries** — every mod registers its own and decides who can see it.
- **Long conversations fit** — the budget comes from the selected model's window, 50K to 1M, or a custom value.
- **Usage is visible** — each turn reports input/output tokens in chat.

---

## 🔌 Supported services

| Item | Detail |
|---|---|
| **API protocol** | OpenAI Chat Completions (default), OpenAI Responses, Gemini API |
| **Built-in providers** | DeepSeek (default), OpenAI, xAI, Google, Qwen, Moonshot, Z.ai, MiniMax, OpenCode, CommandCode |
| **Custom endpoint** | Any OpenAI-compatible base URL, including a local gateway |
| **Auth** | Bearer token; Gemini via `x-goog-api-key` |
| **Model** | Fetch from `/models`, pick under "Choose Model…", or type a model id |
| **Context window** | 50K / 100K / 200K / 500K / 1M, or custom (51,200 – 2,097,152) |
| **Reasoning tiers** | Per provider (DeepSeek: off / low / high / max, default low) |

Weaving publishes the budget only and never crops a request — if it exceeds the window, the provider's error comes back unchanged.

---

## 🚀 Getting started

1. Install Weaving (universal jar) plus **Ferry and Foundry**; Presence is optional.
2. Configure: pause menu → "Tianshu Console" → Weaving → "Add Provider". The default is DeepSeek (`https://api.deepseek.com/v1`, `deepseek-flash`, 100K window) — paste your key, save the provider, then save the page.
3. Try it: say something in game; once the answer starts flowing, the channel is live.

Saving without a key is refused: **"The cloud LLM is not configured: enter the API key under 'Provider Settings'"**.

---

## ⚙️ Settings

Pause menu → "Tianshu Console" → "Weaving"; config at `config/Tianshu/module/weaving.properties`.

| Setting | What it does |
|---|---|
| Enabled | Master switch; validation is skipped while off |
| Provider | One "protocol + endpoint + key + model" set |
| Choose Model / Custom model id | The model actually used |
| Context window | The window that drives the published budget |
| Reasoning tier | Reasoning effort, where the provider supports it |
| Embedding model | Download / delete BGE-M3, choose GPU or CPU |
| Usage pricing | Input / cached-input / output price per million tokens |

**The key is stored in plain text** in this file — not encrypted, never uploaded. Do not share the file, and never ship `weaving.properties` inside a modpack.

---

## 🧠 Local retrieval

- Model: **BGE-M3**, GGUF `bge-m3-Q8_0.gguf`, from `gpustack/bge-m3-GGUF`, Chinese and English.
- Location: `config/Tianshu/module/weaving/model/bge-m3/`; it loads after the speech models once you enter a world.
- GPU by default (999 layers), switchable to CPU; a GPU load failure falls back to CPU once and says so.
- **With it**: local BM25 + vector hybrid search; Tianshu's memory and retrieval run here.
- **Without it**: chat is unaffected, retrieval degrades to lexical matching, and `EMBED` reports unavailable.

---

## ⚠️ Connection and failures

- **Startup retries**: with no configuration or no connection it retries five times with 1 / 2 / 4 / 8 / 16 s backoff while the HUD shows "reconnecting"; after that the module page reports a failed start.
- **No request retries**: a broken stream fails that turn; resending costs another request.
- **Stream timeout**: 120 seconds without a chunk is a timeout.
- **Key rejected**: "The key was rejected: the provider answered HTTP %s…"; mid-conversation it surfaces as `REMOTE_LLM_HTTP_STATUS status=401`.
- **Offline**: being offline never blocks startup; requests fail as transport errors.

---

## ❓ FAQ

**Does it need a network?**
Chat does — it reaches your configured endpoint. Local retrieval works offline once the embedding model is downloaded.

**Can I use a local model server?**
Yes, as long as it exposes an OpenAI-compatible API; add it as a custom provider.

**It keeps saying "Cloud LLM is not ready; reconnecting…".**
The address, the key or the network is wrong, or the model id does not exist at that endpoint. Check the module page and the log.

**What does it cost?**
Whatever your provider charges; Weaving itself is free. Fill in the prices and the module page shows estimated usage.

---

## 🔌 For mod authors

- `LLM.SESSION` — create, read, resume, close, list sessions.
- `LLM.REQUEST` — append one user or tool turn to a session.
- `LLM.REQUEST_ADVANCED` — full history plus a per-round tool catalogue.
- `LLM.CACHE_MANAGE` — register libraries, upsert / patch / delete entries, hybrid search.
- `LLM.PRIMITIVE_QUERY` — TOKEN_COUNT / EMBED / STATUS / USAGE.

Full contract: [LLM interface design](tianshu-weaving/doc/LLM接口设计.md) and [vector library design](tianshu-weaving/doc/libs接口设计.md).

---

## 📚 Documentation

- [LLM interface design](tianshu-weaving/doc/LLM接口设计.md)
- [Vector library design](tianshu-weaving/doc/libs接口设计.md)
- [In-game acceptance plan](tianshu-weaving/doc/织言实机验收方案.md)
- [In-game acceptance record](tianshu-weaving/doc/织言实机验收记录.md)

---

## 📄 License

LGPL-3.0, © 2026 Ero-Dragon. BGE-M3 comes from BAAI (MIT); local inference runs through Foundry's llama.cpp (MIT). Models download on demand from Hugging Face and are not redistributed in the jar.

---

*A thousand words, one woven answer.*
