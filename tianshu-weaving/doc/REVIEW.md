# 织言接口切分剩余缺口（2026-12-05）

| 编号 | 位置 | 现象 | 影响 | 建议 |
|---|---|---|---|---|
| C2 | [织言实机验收方案.md](织言实机验收方案.md):140-144 | 会话路径没有实机跑过；上次验收（11-30/12-01）早于本次变更 | 只有单测与黑盒，没有真实客户端证据 | 两个加载器各跑一轮 W-SES-01..05 |
| D2 | [LlmSessions.java](../src/main/java/com/rheinmetal/tianshu/weaving/service/LlmSessions.java):190 | 会话错误一律把错误码当 message（`new LlmRequestRejectedException(code, code)`） | 协议失败消息里只有码，日志与聊天栏可读性差；调用方仍需读 `errorCode` 分支 | 给可读说明，或区分可重试/不可重试 |