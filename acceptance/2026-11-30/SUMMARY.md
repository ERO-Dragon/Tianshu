# 织言实机验收结果 · 2026-11-30 / 12-01

## 结论

54 条 W-* 用例在 Fabric 与 NeoForge 上各执行一遍，另加三类定点补跑（错 key + 无向量、跨进程重启、受控上游故障）。**每个加载器 53 条已验收，1 条只能靠确定性测试验收**（W-RAG-16，见末节）；没有 FAIL、没有崩溃、没有密钥泄漏。

补跑机制（由本轮新增，均为 Lab 侧，不改产品协议）：

| 开关 | 用途 |
|---|---|
| `-PtianshuLabCases=W-REQ-09,W-PRI-04` | 只跑指定用例 |
| `-PtianshuLabPhase=write\|check` | 跨进程重启两段式（W-RAG-14） |
| `-PtianshuLabLoader=fabric\|neoforge` | 加载器身份断言（W-LIFE-08） |
| `-PtianshuLabFixture=silent\|recover\|sequence` | 启动本地受控上游 `127.0.0.1:18090`（W-REQ-12、W-LIFE-03） |

## 构建与环境

| 项 | 值 |
|---|---|
| 构建 | JDK 21.0.10 编译，产物字节码 Java 17（major 61） |
| 游戏 / 加载器 | Minecraft 1.21.1；Fabric 与 NeoForge 分别独立启动，存档 `cheat` |
| 织言 / Lab / 适配器 | `ffd2a5bd` + 本轮复用修复 / `a9739816` + 本轮探针 / `893eb10c` |
| 真实端点 | `https://api.apigoto.com/v1`，模型 `deepseek-flash`（返回 `reasoning_content`） |
| 受控上游 | Lab 内置 fixture，`http://127.0.0.1:18090/v1`，`com.sun.net.httpserver` |
| 本地端点（第一轮） | llama.cpp build 12864（CPU），Qwen3-4B-Q4_K_M |
| 向量模型 | BGE-M3 Q8_0，`embeddingDimension=1024` |

## 逐项结果（每加载器）

| 范围 | 用例数 | 已验收 | 未在实机验收 |
|---|---|---|---|
| W-ENV 环境与响应契约 | 3 | 3 | 0 |
| W-REQ 推理请求 | 13 | 13 | 0 |
| W-RAG 缓存与检索 | 16 | 15 | 1（W-RAG-16） |
| W-PRI 原语查询 | 6 | 6 | 0 |
| W-SVC 公开服务 | 8 | 8 | 0 |
| W-LIFE 生命周期与集成 | 8 | 8 | 0 |
| **合计** | **54** | **53** | **1** |

## 定点补跑的证据

| 用例 | 之前 | 现在 | 证据 |
|---|---|---|---|
| W-REQ-03 思考隔离 | SKIP：模型不产生 reasoning | **PASS**：thinking 留在独立字段，capture-off 正文无思考 | `full-real-api.json` |
| W-REQ-09 拒绝凭据 | SKIP：需受控端点 | **PASS**：错 key 下失败，报文不含 `sk-`/Bearer | `targeted-rejected-key-no-vector.json` |
| W-PRI-04 无向量分支 | SKIP：向量通道已加载 | **PASS**：EMBED 返回 `LLM_EMBEDDING_UNAVAILABLE`，TOKEN_COUNT 仍完成 | 同上 |
| W-RAG-14 重启回读 | SKIP：探针不能重启自身 | **PASS**：进程 1 写入、进程 2 命中 1 条 | `restart-write.json` + `restart-check.json` |
| W-LIFE-06 主线程不被阻塞 | SKIP：需人工观察 | **PASS**：流式期间 3 次客户端线程读取，median 6 ms / worst 7 ms | `full-real-api.json` |
| W-LIFE-08 加载器身份 | SKIP：单次运行无法继承 | **PASS**：判定为 fabric / neoforge，未同时出现两个加载器 API | `full-real-api.json` |
| W-REQ-12 静默端点 | SKIP：真实端点不会静默 | **PASS**：静默流以失败收尾，随后一次请求完成 | `fault-fixture.json` |
| W-LIFE-03 断源恢复 | SKIP：需可控上游 | **PASS**：503 失败后下一次请求完成 | `fault-fixture.json` |

整机结果：

| 运行 | 全部用例 | 织言 W |
|---|---|---|
| Fabric 全量（真实端点） | 127 PASS / 11 SKIP / 2 FAIL | 48 PASS / 6 SKIP |
| Fabric 定点（错 key + 无向量） | 2 PASS | 2 PASS |
| Fabric 重启两段 | 各 1 PASS | 1 PASS |
| Fabric 故障上游 | 2 PASS | 2 PASS |
| NeoForge 全量（真实端点，含写入阶段） | 127 PASS / 11 SKIP / 2 FAIL | 49 PASS / 5 SKIP |
| NeoForge 定点 | 2 PASS | 2 PASS |
| NeoForge 重启 check | 1 PASS | 1 PASS |
| NeoForge 故障上游 | 2 PASS | 2 PASS |

两端的 2 个 FAIL 固定是：`SELF-CHECK-1`（故意失败的自检）与 `ACC-USE-1`（Lab 自带方块/实体工作流用例，在 `cheat` 存档里目标超距或实体不存在，与织言无关）。

## W-RAG-16 的验收与一处实现修复

方案期望「`SEARCH_MODID` 跨库复用查询向量：期望 1 次」。织言没有向调用方暴露计数，实机读不到，因此改用确定性测试计量，**结果发现实现不符**：`LlmRagStorageService.searchLibraries` 在循环里逐个库调用 `searchEntries(uid, queryText, …)`，每个库各自算一次向量——3 个库实测 3 次。

已修复为整次共享检索只算一次：

```java
float[] queryVector = embeddingAvailable() ? embedQueryVector(queryText) : null;
for (library : candidates) {
    entries = queryVector == null
        ? searchEntries(library.uid(), queryText, topK, threshold)
        : cache.searchEntries(library.uid(), queryText, queryVector, topK, threshold);
}
```

修复后 3 个库实测 1 次；新增回归测试 `RagSharedSearchReuseTest`（织言测试树，断言 3 个库匹配且只 1 次 embedding）。织言全量：**374 项 / 0 失败 / 3 跳过**。

这一条在实机报告里仍是 SKIP，原因写明「无对外计数，契约由 `RagSharedSearchReuseTest` 持有」，属于观测面缺失而不是未验证。

## 非织言问题

- `ACC-USE-1`：Lab 自带工作流用例，依赖 `cheat` 存档场景；两端同处失败，换世界或修场景即可。
- 本地 llama 的 Vulkan 崩溃：二进制是 11-30 21:39–21:43 新换的，驱动 595.79 下 `0xC0000005`；CPU 路径正常，验收期间临时移开 `ggml-vulkan.dll`，结束已还原。