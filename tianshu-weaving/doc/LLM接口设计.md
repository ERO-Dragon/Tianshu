# LLM 协议接口设计

> 织言提供基础会话和自定义请求两种模式。基础模式按会话组装上下文，自定义模式由调用方提交完整消息列表。工具的授权、执行及结果由调用方负责。

## 1. 能力一览

| 能力 | Payload | 说明 |
|---|---|---|
| `LLM.SESSION` | `LLMSessionPayload` | 创建、读取、关闭和恢复调用模组的持久会话 |
| `LLM.REQUEST` | `LLMPromptRequestPayload` | 基础模式，按会话追加本轮输入 |
| `LLM.REQUEST_ADVANCED` | `LLMPromptRequestPayload` | 高级模式，由调用方提交完整历史与本轮工具目录 |
| `LLM.CACHE_MANAGE` | `LLMCacheManagePayload` | RAG 库注册与条目的增删改查、检索 |
| `LLM.PRIMITIVE_QUERY` | `LLMPrimitiveQueryPayload` | token 估算、embedding、运行态快照 |

响应类型：

| 请求 | 响应 |
|---|---|
| `LLM.SESSION` | `LLMSessionResultPayload` |
| 两个推理入口 | `LLMPromptResultPayload`（终态结果） |
| 两个推理入口开启 `stream=true` | `LLMPromptStreamChunkPayload`（分片 + 结束帧），随后仍有终态结果 |
| `LLM.CACHE_MANAGE` | `LLMCacheManageResultPayload` |
| `LLM.PRIMITIVE_QUERY` | `LLMPrimitiveResultPayload` |

模块 id 为 `module.llm`，能力名由本模块在装配期注册。

### 基础模式的调用顺序

1. 向 `LLM.SESSION` 发送 `{"action":"CREATE","systemPrompt":"…","tools":[{"name":"count","description":"查询数量","parametersJson":"{}"}]}`，从 `LLM_SESSION_RESULT` 读取 `sessionId`。系统提示和工具目录均可省略。
2. 向 `LLM.REQUEST` 发送 `{"sessionId":"…","requestId":"turn-1","messages":[{"role":"user","content":"…"}],"stream":true}`。织言取出会话历史，追加本轮输入，并将创建时声明的工具目录按原顺序发给端点。流式、思考捕获和采样选项逐次指定。
3. 如果终态结果含有 `toolCalls`，由调用模组执行工具，再向同一入口发送 `{"sessionId":"…","requestId":"turn-2","messages":[{"role":"tool","toolCallId":"调用 ID","content":"执行结果"}]}`。多个工具结果分别使用对应的 ID。织言负责回填上一轮的助手消息。
4. 向 `LLM.SESSION` 发送 `{"action":"READ","sessionId":"…"}` 可读取已保存的有序消息，包括系统提示、工具调用、工具结果及已保存的思考。发送 `CLOSE` 释放活动会话，关闭后仍可 `READ`。关闭、空闲回收或进程重启后，先发 `{"action":"RESUME","sessionId":"…"}` 恢复会话，再发下一轮增量。

会话归属取自协议信封的来源模组。基础模式在织言的 `cache/<来源模组>/<创建日期>_<sessionId>.json` 保存初始消息与工具目录。之后每个成功轮次向同名 `.jsonl` 文件追加一行 UTF-8 JSON，包含本轮新增消息和助手回复。备份时应保留两个文件。旧版 `.json` 快照可直接恢复，下一轮开始追加日志。每轮写盘成功后新历史才可见。生成期间读取会返回此前已完成的历史，同时追加或关闭会返回 `LLM_SESSION_BUSY`。同一织言服务实例内所有来源模组共享活动会话名额，数量由 `sessionCapacity` 控制（默认 256），空闲回收由 `sessionIdleMinutes` 控制（默认 30 分钟）。工具目录是独立的请求字段，每轮只发送一份。供应商决定是否命中其提示缓存。

基础会话仅接受新增的 user 和 tool 消息。调用方在 CREATE 时确定系统提示和有序工具目录。需要编辑既有历史或逐轮替换工具时，使用高级入口。CLOSE 和空闲回收释放内存名额，磁盘归档长期保留。

调用 `LLM.SESSION` 时，`{"action":"LIST"}` 返回本来源名下的活动及已关闭归档，`sessions` 的每项包含 `sessionId` 和 `creationDate`。列表按创建日期降序，同日按 ID 排序。调用 `{"action":"DELETE","sessionId":"…"}` 永久删除本来源的指定归档及增量日志，同时释放活动名额。生成期间删除返回 `LLM_SESSION_BUSY`，完成删除后 READ 和 RESUME 返回 `LLM_SESSION_NOT_FOUND`。

织言配置项 `responseLimitBytes` 控制一次推理读取的响应体字节数，默认 33554432（32 MiB），JSON 和 SSE 共用。`sessionTurnLimitBytes` 控制新建会话快照或单条追加记录的 UTF-8 字节数，默认 67108864（64 MiB）。计数包括序列化后的媒体、续接数据及日志换行。两项均接受正整数字节数。超限的写入会回滚，已有归档仍可读取；来源模组可通过 DELETE 显式删除。

使用高级模式的 Java 调用方可直接将终态结果的 `assistantMessage()` 返回值加入下一轮历史。切换模型、端点或协议时，应移除历史的 `continuation`。基础模式可为新模型新建会话。Responses 端点返回加密推理项时织言才可回填该项；Gemini 的签名片段须随原文和工具调用一起回填。调用方可按需展示 `thinkingContent`，应将 `continuation` 作为不透明数据保存，其中可能含有签名所对应的原文。

### 查询基础会话的窗口占用

向 `LLM.SESSION` 发送 `{"action":"STATUS","sessionId":"…"}`。原调用模组可以查询活动或已关闭的会话。织言只返回已提交历史的 `contextUsage`，消息列表为空。查询在本地完成。

| 字段 | 含义 |
|---|---|
| `messageCount` | 已提交的消息数，包含系统提示、工具结果与助手回复 |
| `estimatedPromptTokens` | 以当前模型估算续接已有历史需要的输入 token，计入工具目录、工具调用和按端点协议回填的思考。下一条新消息需另外计入 |
| `contextWindowTokens` | 当前模型配置的总窗口，0 表示未知 |
| `promptBudgetTokens` | 按织言现有策略预留输出和安全余量后的输入预算 |
| `remainingPromptTokens` | 输入预算减去当前占用估算，最低为 0。窗口未知时为 null |

最近一次成功写入会话的请求若收到供应商的 `prompt_tokens`，`contextUsage.lastRequest` 会返回 `promptTokens`、当轮配置的 `contextWindowTokens` 和百分数 `windowPercent`。例如 8192 / 32768 返回 25.0。窗口未知只影响百分比。该轮未上报输入计数、新会话或旧档无记录时，`lastRequest` 为空。推理终态的 `usage.promptTokensReported` 可区分明确上报的 0 和缺失计数。

窗口占用率可用 `estimatedPromptTokens / contextWindowTokens` 计算，窗口未知时不计算。单次推理的实际用量仍从终态结果的 `usage` 读取。

`LLM.PRIMITIVE_QUERY` 的 STATUS 返回当前配置的生成模型 `modelId` 和提供商 `providerId`，可与 embedding 模型名独立读取。

### 高级模式与旧调用迁移

**破坏性变更。** 旧版将完整历史发往 `LLM.REQUEST`。新版同一请求若省略会话 ID，会收到 `LLM_SESSION_ID_REQUIRED`。原来以完整 `messages` 请求 `LLM.REQUEST` 的调用方，将能力名改为 `LLM.REQUEST_ADVANCED`，沿用 `LLM_PROMPT_REQUEST` 及原有结果处理方式。每次发送完整历史和当轮可用工具，省略 `sessionId`。需要逐轮变更工具目录的调用方使用此入口。

## 2. 推理请求

### 2.1 请求字段

| 字段 | 默认 | 说明 |
|---|---|---|
| `requestId` | `"llm.request"` | 调用方生成的请求标识，用于响应关联与日志 |
| `sessionId` | `null` | 基础模式必填，高级模式省略 |
| `messages` | 空 | 基础模式仅传本轮 `user` 或 `tool` 消息。高级模式传有序完整历史，可使用 `system` / `user` / `assistant` / `tool`，未知角色降级为 `user`。字段见下文 |
| `tools` | 空 | 基础模式在 CREATE 声明。高级模式在本次请求声明（`name` / `description` / `parametersJson`）；**空 = 不提供工具**，此时请求体与没有工具传输时完全一致 |
| `toolChoice` | `null` | 原样下发的 `tool_choice`（`auto` / `none` / `required` 或指定函数）；`null` 不发该字段，让端点用自己的默认 |
| `stream` | `false` | 默认向端点请求完整 JSON。开启时请求 SSE，先发布分片与结束帧，再返回终态结果。 |
| `captureThinkingContent` | `false` | 要求把供应商的 reasoning 文本放到独立通道；正文永不混入 |
| `maxTokens` | `0` | 最大生成 token；`0` 表示不额外限制 |
| `reasoningTier` | `null` | 该模型推理档位的序号；`null` = 端点默认。见 2.2 |
| `sampling` | 空 | 采样覆盖项，见 2.3 |

空消息列表会在发出请求前被拒绝，错误码 `LLM_EMPTY_MESSAGES`。

**工具是传输，不是编排**：目录、授权、执行、结果裁剪、轮次上限都由调用方决定；织言只负责把 `tools` 按供应商协议下发、把模型返回的 `tool_calls` 结构化上交、并把调用方回填的 `tool` 消息原样发回去。消息字段如下：

| 字段 | 说明 |
|---|---|
| `role` | 见上表；`tool` 是工具结果消息 |
| `thinkingContent` | 助手消息的可选思考文本。已适配的 DeepSeek 接口在本轮提供工具或该助手消息含工具调用时，将其编码为 `reasoning_content` |
| `content` | 可见文本；工具调用轮次里通常为空 |
| `toolCallId` | `tool` 消息所回答的调用 id（`tool_call_id`） |
| `toolCalls` | `assistant` 消息回放的调用列表（provider 要求在结果之前先看到它） |

自定义模式可以在成功后用 `result.assistantMessage()` 取得含正文、已捕获的思考和工具调用的助手消息。需要回填思考的自定义调用应开启捕获，并将历史用于原模型与端点。在基础模式下，织言会为支持思考回填的端点保留续接所需的思考文本，`captureThinkingContent` 单独控制本次推理结果和增量的展示。

自定义模式的两轮写法：先发 `tools` 拿到带 `toolCalls` 的终态结果 → 执行 → 下一轮把 `assistant`（带 `toolCalls`）+ `tool`（带 `toolCallId`）追加进消息里再发。

两个可选请求字段由“条目兼容开关”决定（`wireCompat`，设置页自定义模式可编辑）：

- `stream_options.include_usage` 只在条目允许时发送——老网关收到未知字段会回 400，而不是忽略；
- 生成长度上限默认 `max_tokens`；新模型可以改成 `max_completion_tokens`。

内置 DeepSeek 条目使用默认值（发送 include_usage、使用 max_tokens）。

### 2.2 推理档位

调用方只使用**序号**：每个模型有一条从 0 开始的有序档位表，`0` 是模型支持的非思考档，其余序号依次是提供商官方的档位名。表长与名称由提供商 profile 的数据决定，织言不写死 `low/medium/high` 这类字面量。

- 请求：`reasoningTier`；`null` 表示“用这个模型的默认档”，不是“什么都不发”——端点自己的默认往往是高档，所以默认档必须显式编码出去；
- 能力查询：`LLM.PRIMITIVE_QUERY`（`queryType=STATUS`）返回 `reasoningTierCount`、`reasoningIncludesNoThinking`、`reasoningDefaultTier`、`reasoningLevels`（index = tier，非思考档在 `levels` 中没有条目）；
- 越界：请求超出当前梯子时夹到最近档，模型切换后旧序号不会让请求失败；
- 无控制：`reasoningTierCount=0` 的模型（例如没有档位数据的自定义提供商）完全不发送推理字段。

提供商的“线协议形状”仍是代码，档位名称与顺序是数据：

| wire | 线上字段 | 编码 |
|---|---|---|
| `DEEPSEEK_THINKING` | `thinking.type` + `reasoning_effort` | tier 0 → `disabled`；其余 → `enabled` + 该 tier 的官方名称 |
| `OPENAI_EFFORT` | `reasoning_effort` | 该 tier 的官方名称；没有非思考槽时第一项就是最低档 |
| `NONE` | 无 | 不发送 |

DeepSeek 内置档位表：`[非思考, low, high, max]`，**默认 tier 1（low）**。如果官方以后增加 `medium`，只需在数据里插入一项，序号自然变化；不做名称之间的别名折叠。

织言**不提供“模型预设”**：模型迭代很快，把某几个模型绑进预设表只会很快过期。内置提供商的梯子是提供商 profile 的数据；没有档位数据的提供商就是“无控制”，调用方按 `reasoningTierCount=0` 处理。

`captureThinkingContent` 与档位正交：前者决定是否把 reasoning 文本回传，后者决定生成多深。DeepSeek 思考模式不接受 `temperature` / `frequency_penalty` / `presence_penalty`，这些字段仍会发送但被端点忽略；`top_p` 的行为随模型而变。

### 2.3 `SamplingPayload`

| 字段 | 说明 |
|---|---|
| `temperature` | `0..2`，越界丢弃 |
| `topP` | `0..1`，越界丢弃 |
| `frequencyPenalty` | `-2..2`，越界丢弃 |
| `presencePenalty` | `-2..2`，越界丢弃 |

`null` 表示跟随模型目录中该模型的默认采样；请求里给出的值优先。协议层只发送这四个字段，其它采样参数不属于 OpenAI 兼容完成接口。

### 云端协议与工具续接

自定义提供商的 API 协议可以选择 Chat Completions、OpenAI Responses 或 Gemini。现有配置默认使用 Chat Completions。Responses 的地址可填写版本根路径或完整的 `/responses` 路径。原生 Gemini 填写版本根路径，例如 `https://generativelanguage.googleapis.com/v1beta`。Gemini 默认使用 `x-goog-api-key`，其他协议使用 Bearer。自定义密钥请求头可通过模型条目的 `wireCompat` 第四段指定，例如 `1;MAX_TOKENS;RESPONSES;api-key`。

基础模式自动保存下一轮需要的助手消息。高级模式将完整的 `result.assistantMessage()` 追加到历史，再追加对应的 tool 结果。`continuation` 携带同一端点和模型需要的 Responses 加密推理项或 Gemini 签名。展示思考请读取 `thinkingContent`。端点只提供摘要时，该字段保存摘要。

user 消息的 `parts` 可按顺序追加文本、图片、音频或文件。二进制内容填写 `mimeType`，并在 `data`（base64）与 `uri` 中选一个。具体模型和协议决定可用的组合。请求的 `responseFormat` 可指定 JSON 对象或具名 JSON Schema，例如 `{"name":"answer","schemaJson":"{\"type\":\"object\"}","strict":true}`。本地上下文估算不含精确的媒体 token 数量，实际消耗以供应商用量为准。

Chat Completions 在收到结束标记或明确的结束原因后完成本轮。此前发生断流会返回失败。遇到明确指出传输字段不受支持的 HTTP 400 或 422 时，织言可省略流式用量选项，或换用等价的 token 上限字段。每类最多调整一次，并在当前客户端内复用。推理档位由调用方选择。

### 2.4 流式语义

- 正文分片：`text` 非空，`finished=false`。分片**按 25ms 窗口合批**，首片立即发出，慢流逐 token、快流一帧可含多个 token；调用方只能按 `index` 顺序追加文本，不能假设一帧等于一个 token。
- thinking 分片：`thinkingContent` 非空，`text` 为空（仅当请求要求捕获）；与正文同样合批。
- 结束帧：`finished=true`，带 `finishType`（`COMPLETED` / `CANCELLED` / `FAILED`）和 usage，失败时带 `errorMessage`。结束帧的 `text` 和 `thinkingContent` 均为空，完整内容从终态结果读取。
- 结束帧之后仍会收到 `LLMPromptResultPayload`；`index` 严格递增，调用方应按 `index` 拼接——分片经协议运行时派发，可能由不同工作线程送达，按到达顺序拼接会打乱正文。
- 取消或中断时：结束帧 `CANCELLED`，终态结果同样为 `CANCELLED`，正文是本轮已经发出的部分。
- 供应商以 `finish_reason=content_filter` 结束流时按失败处理：终态 `FAILED`、`errorCode=LLM_INFERENCE_FAILED`、消息含 `REMOTE_LLM_CONTENT_FILTERED`。被过滤机制截断的回复不能当作完整回答交给调用方。
- 供应商以 `finish_reason=length` 结束（达成长度上限）时，已生成的部分仍是可用文本，终态保持 `COMPLETED`，并把 `truncated` 置为 `true`。截断只对**已完成**的回答成立：`CANCELLED` / `FAILED` 的文本是被中断请求的前缀，状态本身已经说明，`truncated` 恒为 `false`。流式请求的结束帧语义不变（仍是 `COMPLETED` + 已发送文本），截断事实随其后必到的终态结果交给调用方——**一种信息只有一个落点**。
- 非 2xx 时错误体里的供应商错误码被提取进消息：`REMOTE_LLM_HTTP_STATUS status=400 code=model_not_found body=…`。读 `error.code`，其次顶层 `code`，再次 `error.type`；错误码按供应商原文截断后进入消息，仍未脱敏之外的任何字段都不外泄。
- 工具调用**不产生分片**：供应商把 `tool_calls` 按 `index` 分帧下发（`id` / `name` 通常只在首帧，`arguments` 被切开），织言在传输层按 `index` 累积成完整调用，只随终态结果一次交出。调用方拿到的 `toolCalls` 永远是可以直接执行的（`argumentsJson` 已拼完整），不需要自己拼 JSON；代价是界面上看不到"正在生成调用"的过程。

### 2.5 终态结果

| 字段 | 说明 |
|---|---|
| `requestId` | 对应请求 |
| `status` | `COMPLETED` / `CANCELLED` / `FAILED` |
| `text` | 可见正文 |
| `thinkingContent` | 结构化 reasoning；不混入 `text` |
| `errorCode` / `errorMessage` | 失败原因 |
| `toolCalls` | 模型请求的调用（`id` / `name` / `argumentsJson`）；空 = 这次回答不调工具。工具调用轮次的 `text` 通常为空——**"没有正文"不等于"没有回答"** |
| `truncated` | 已完成但被供应商的长度上限截断（`true` 时 `text` 不是完整回答）；只有 `COMPLETED` 可能为 `true` |
| `usage` | `promptTokens` / `completionTokens` / `thinkingTokens` / `outputTokens` / `totalTokens` |

`usage` 来自供应商返回的真实用量；`outputTokens = completionTokens + thinkingTokens`。未报告时为零值，不猜测。

响应侧对中转站的字段差异是宽容的，不假设只有一种写法：

- reasoning 依次读 `reasoning_content` / `reasoning` / `reasoning_text`，取第一个非空（有的网关两个字段同时给相同内容，取第一个避免重复）；
- 缓存命中读 `prompt_tokens_details.cached_tokens`（OpenAI / OpenRouter）、`prompt_cache_hit_tokens`（DeepSeek）、`cached_tokens`（Kimi）；只有 hit 而没有 miss 时，用 `prompt_tokens − hit` 推导 miss；
- `usage` 可以出现在任意一帧，也接受旧式 `choices[0].usage`；
- `[DONE]` 缺失时按流结束处理。

### 2.6 错误码

| 码 | 含义 |
|---|---|
| `LLM_SERVICE_NOT_READY` | 云端通道尚未就绪 |
| `LLM_EMPTY_REQUEST` | 请求对象为空 |
| `LLM_EMPTY_MESSAGES` | 消息列表为空 |
| `LLM_INFERENCE_FAILED` | 供应商失败、非 2xx、超时或流中断 |
| `LLM_REQUEST_FAILED` | 请求转换或执行过程失败（兜底码） |
| `LLM_REQUEST_CANCELLED` | 调用方取消 |
| `LLM_REQUEST_INTERRUPTED` | 执行线程中断 |
| `LLM_SESSION_ID_REQUIRED` | 基础请求缺少会话 ID。先 CREATE，或将完整历史改发高级入口 |
| `LLM_ADVANCED_SESSION_ID` | 高级请求携带了会话 ID。移除该字段 |
| `LLM_SESSION_INPUT_ROLE` | 基础模式每轮仅接受 user 或 tool 增量。系统提示放入 CREATE，完整历史使用高级入口 |
| `LLM_SESSION_TOOLS_ON_CREATE` | 基础模式在 CREATE 声明工具。续写时省略工具目录 |
| `LLM_INVALID_SESSION_REQUEST` | 检查管理动作及信封来源，再发送有效请求 |
| `LLM_SESSION_NOT_FOUND` | 确认来源和 ID。已关闭的归档先 RESUME 再追加 |
| `LLM_SESSION_BUSY` | 同一会话正在生成或恢复，等待在途操作结束再试 |
| `LLM_SESSION_LIMIT` | 活动会话已满。释放自己的闲置会话，或待空闲回收后重试 |
| `LLM_SESSION_STORAGE_FAILED` | 检查磁盘和归档，再 READ 核实历史。上游可能已产生费用，重发会再次调用模型 |
| `LLM_SESSION_RECORD_TOO_LARGE` | 缩小初始系统提示、工具目录或单轮内容；生成后的归档失败仍可能产生上游用量 |
| `LLM_INVALID_CONTENT_PART` / `LLM_INVALID_CONTENT_ROLE` | 检查媒体类型、MIME 和来源，媒体片段只用于 user 消息 |
| `LLM_UNSUPPORTED_FILE_URI` / `LLM_UNSUPPORTED_AUDIO_INPUT` / `LLM_UNSUPPORTED_AUDIO_FORMAT` | 当前协议无法编码指定的媒体输入 |
| `LLM_INVALID_RESPONSE_FORMAT` | 检查结构化输出的名称和 JSON Schema 对象 |
| `LLM_INVALID_TOOL_CHOICE` / `LLM_INVALID_TOOL_ARGUMENTS` / `LLM_UNKNOWN_TOOL_CALL` | 检查所选协议的工具策略、参数对象和历史调用 ID |
| `LLM_CONTINUATION_MISMATCH` / `LLM_INVALID_CONTINUATION` | 检查来源端点、模型、角色和回填数据 |
| `LLM_REASONING_TIER_UNSUPPORTED` | 端点拒绝当前档位，选择支持的档位后重试 |

Java 调用方可用 `LLMSessionResultPayload.recoveryFor(errorCode)` 获取会话错误的处理类别。

响应体超过配置上限时，终态为 `LLM_INFERENCE_FAILED`，详情含 `REMOTE_LLM_RESPONSE_TOO_LARGE`。取消与中断按类型判定：`CancellationException` → `LLM_REQUEST_CANCELLED`，线程中断 → `LLM_REQUEST_INTERRUPTED`，不靠比较错误文本。

## 3. `LLM.CACHE_MANAGE`

只做 RAG 数据面，不做提示词注入：调用方检索到内容后自己拼进 `messages`。

| 操作 | 说明 |
|---|---|
| `UPSERT_ENTRY` / `PATCH_ENTRY` / `DELETE_ENTRY` / `CLEAR_UID` | 条目写入、局部更新、删除、清空 |
| `REGISTER_LIBRARY` / `UNREGISTER_LIBRARY` | 库登记与注销；`uid` 是库，`modid` / `tags` / `visibility` 只用于共享发现 |
| `QUERY_UID` | 查询库是否存在 |
| `SEARCH_UID` | 只检索一个库 |
| `SEARCH_MODID` / `SEARCH_TAGS` | 检索共享库，命中多个库时一次查询只生成一次 query 向量 |
| `SEARCH_INLINE_CONTENTS` | 只检索请求携带的文本，不写库、不触发持久化 |

检索为 BM25 + 向量的混合检索：embedding 不可用时退化为纯词法；只有向量没有文本的条目只参与向量检索。命中条目返回 `entryId`、`content`、`score`。

运行态能力跟随向量 lane：没有绑定向量引擎时（未下载向量模型、加载失败、模块未启动），`LLM.CACHE_MANAGE` 在运行态标记为 **FAILED**，原因写明“没有向量模型，检索会退化为纯词法”。处理器本身不阻断请求——纯词法检索、`SEARCH_INLINE_CONTENTS` 和自带向量的写入仍可用——状态是给消费者在发请求之前判断用的。`LLM.PRIMITIVE_QUERY` 不需要向量，始终 ready。

### 3.1 存储

持久 RAG 位于 `config/Tianshu/module/llm/ragCache/entries/`，按 `uid` 分文件；命名空间由向量模型决定，模型变化后旧向量被视为不可用并等待重建。写入先更新内存，磁盘按约 1 秒 debounce 合并；`CLEAR_UID` 立即删除；模块停止时 flush。

## 4. `LLM.PRIMITIVE_QUERY`

### 4.1 `TOKEN_COUNT`

发送前的 prompt 大小**估算**。云端没有“只数不生成”的接口，所以这里用本地估算器，并在每次真实请求后用供应商返回的 `prompt_tokens` 校准。它不用于计费：计费与账本使用 2.4 的真实 usage。

输入为 `text` 或 `messages`；两者可同时给出，按顺序拼接。

### 4.2 `EMBED`

对 `texts` 调用本地向量引擎。引擎未就绪时返回 `LLM_EMBEDDING_UNAVAILABLE`；执行失败返回 `LLM_EMBED_FAILED`。每条结果包含 `text`、`dimension`、可选 `vector`、`embeddingModelName`、`embeddingNamespace`。

两个开关互相独立：`includeVector` 只决定是否回传 `vector`，`includeEmbeddingDetails` 只决定是否回传 `embeddingModelName` / `embeddingNamespace`；`dimension` 总是返回（它是向量的长度，不是可选详情）。

### 4.3 `STATUS`

```java
record LLMRuntimeSnapshotPayload(
    boolean ready,
    boolean embeddingAvailable,
    int embeddingDimension,
    int contextSize,            // 模型声明的上下文容量
    int contextTokenBudget,     // 容量 − 输出保留 − 头部余量
    String embeddingModelName,
    String embeddingNamespace,
    int reasoningTierCount,
    boolean reasoningIncludesNoThinking,
    int reasoningDefaultTier,
    List<String> reasoningLevels, // index = tier；非思考档没有条目
    String failureMessage,
    long sampledAtMillis
)
```

调用方做 prompt 预算时消费 `contextTokenBudget`；选择推理档位时消费 `reasoningTierCount` / `reasoningIncludesNoThinking` / `reasoningDefaultTier`，并只把序号放进请求。

## 5. 运行时

- 云端通道只校验配置（地址、密钥、模型）；启动不发送探测请求，网络断开不影响模块就绪。
- 上下文容量来自所选模型条目声明的 `contextWindowTokens`（档位 50K / 100K / 200K / 500K / 1M，或自定义值）。预算公式为
  `容量 − 512 输出保留 − headroom`，headroom 为 prompt 窗口的 6.25%，钳位 4096..32768 并向上取整到 1024。
- 条目声明的是“织言对调用方承诺的预算”，不是供应商原始上限：预设模型用预设窗口；清单外、实时列表新增或手输 id 的模型默认 **200K**（`WeavingContextTiers.defaultWindow()`）。玩家可在自定义模式里选档位，或选“自定义…”直接填 tokens。织言**只公布、不拦截**，超预算请求不会在这里被拒绝或裁剪。
- 向量引擎是本机唯一加载的模型：进世界后延迟数秒在模型加载 lane 上启动；GPU 失败自动回落 CPU（`DEGRADED`），两级都失败才 `UNAVAILABLE`。
- **向量模型是可选的**：未下载时云端通道照常工作，`STATUS` 报 `embeddingAvailable=false`，只有检索、`EMBED` 以及依赖检索的模组（如天枢）不可用。设置页不以“已下载”作为配置云端模型的前提。
- 向量引擎起不来**不会**让云端通道失败：聊天不依赖检索，此时只有 RAG / `EMBED` 报不可用。
- 原生模型加载经过进程级串行闸门，与听澜 / 回响的语音模型互斥。
- 向映迹报告 `llm.model.load`（加载）、`llm.runtime.reconnecting` / `llm.runtime.error`（氛围状态）；映迹缺席时完全旁路。请求本身不产生映迹活动，那属于调用方的一轮对话。
- 取消或线程中断会中止底层 HTTP 交换，而不是让读者线程继续读到超时；中断标志会被恢复，交给上层决定。
- 每个请求还会在 scheduled lane 上挂一个截止任务：供应商接上流后若不再发字节，截止到点会关闭响应体并按 `REMOTE_LLM_STREAM_TIMEOUT` 报失败，不会让读者线程一直阻塞在 `readLine()` 上。
- **内置提供商预设**：DeepSeek、OpenAI、xAI（Grok）、Google Gemini、通义千问（DashScope 兼容模式）、Moonshot Kimi、智谱 GLM。每个预设固定一个默认模型和一小份常用模型清单，端点、窗口、默认模型、推理梯子、请求兼容开关与余额接口都是数据；玩家可在表单里切换模型，或用“选择模型…”从端点实时拉取。
  - 预设在 `com/rheinmetal/tianshu/weaving/settings/llm_providers.json`，不是 Java 常量：上游改名只改数据，后续刷新预设也可以只替换资源。
  - 预设的模型清单/窗口取自 DeepSeek Harness 的 provider catalog（2026-11 快照），非官方承诺；上游改 ID 时用自定义模式覆盖即可。
  - 只有 OpenAI 与 Gemini 预设携带 `OPENAI_EFFORT` 推理梯子；xAI / Qwen / Kimi / GLM 不猜 `reasoning_effort`，梯子为“无控制”，玩家可在自定义模式自行声明。
  - OpenAI / xAI 预设使用 `max_completion_tokens`；其余使用 `max_tokens`。
  - `/models` 只返回 id，不含上下文窗口：picker 对预设清单内已有的模型使用清单里的窗口，清单外的新模型才回落到预设默认窗口。

## 6. 边界

基础模式由织言保存会话历史、按顺序追加新消息，并按供应商协议回放工具调用、结果和适用的思考内容。高级模式由调用方提交完整历史及当轮工具目录。两种模式共享推理、流式返回、用量和错误处理。

调用方负责业务提示词、人格、记忆、RAG 注入与上下文裁剪，以及工具授权、执行、结果裁剪、轮次上限和重试策略。任务调度、优先级和抢占由宿主及调用方决定。

## 7. 用量与余额

纯协议调用方发送 `LLM.PRIMITIVE_QUERY`，指定 `queryType=USAGE`。结果的 `usage` 只含信封来源模组在当前账本生命周期内的累计计数，包括有用量记录的请求数、输入与输出 token、命中与未命中 token、上报缓存分项的请求数。进程重启后重新累计。

进程内调用方通过 `LlmModuleService.usageSnapshot()` 读取按来源模组累计的用量。推理终态的 `usage` 属于单次调用。

- 每个请求结束后按 envelope 的 `sourceId` 记入本地账本：请求数、输入 / 输出 token、缓存命中断言（供应商报告才有）。
- 本地计价按配置的每百万 token 单价估算，仅供对账，**不是账单**。
- 剩余余额来自供应商账户接口；**没有可用接口时显示“未知”，绝不以 0 代替**。

余额也是**条目数据**（`LlmBalanceSpec`，配置键 `balance`，形如 `wire;/path`），读取顺序：条目覆盖 → 内置提供商 profile → `NONE`。

| wire | 端点 | 回答 | 币种 |
|---|---|---|---|
| `DEEPSEEK` | `GET {origin}/user/balance` | `balance_infos[].total_balance` | 回答里声明的货币，优先 CNY |
| `MOONSHOT` | `GET {baseUrl}/users/me/balance` | `data.available_balance` | USD（文档定义） |
| `OPENAI_BILLING` | `GET {baseUrl}/dashboard/billing/subscription` + `…/usage` | 上限 − 已用（`total_usage` 是**美分**） | USD |
| `NONE` | 无 | 报“该平台不提供余额查询接口” | — |

- 内置预设里只有 DeepSeek 与 Kimi 带 `balance`；OpenAI / xAI / Gemini / 通义 / 智谱没有公开的余额接口，保持 `NONE`，不借别人的端点。
- 自定义模式可以选这四种形状并覆盖路径（留空用该形状的默认路径）：中转站只要实现了上面某一种回答就能出余额，不需要改代码。
- 路径只能是相对路径（以 `/` 开头、不含 `://`）：密钥只会发往条目自己配置的地址。
- 余额查询失败一律报“未知”：401/403 是“密钥被拒绝”，其它状态是“提供商返回错误”，读不懂是“结构无法识别”，连不上是“网络请求失败”。诊断行只带状态与币种，**不带金额、不带密钥**。
- 超上限的账单型余额夹到 0（“没有余量”），不显示负数。
