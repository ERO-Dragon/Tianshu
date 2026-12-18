# minecraft:entity.scan

按身体周围的距离搜索方块和实体。`blocks` 与 `entities` 至少提供一项筛选条件。方块支持精确方块 ID 或 `#命名空间:标签`，实体支持实体类型 ID、实体 UUID 或 `#命名空间:标签`。

`radius` 默认 8，最大 16。结果按距离从近到远排序。`candidateBudget` 是每种已请求结果的候选预算，默认 4096，最大 8192。方块候选是球形半径内的方块位置。实体候选是在扫描区域外接盒的服务器实体查询中，经过球形范围和筛选条件匹配后收集的实体。该预算限制收集和处理的匹配实体数量，空间索引仍可能检查额外的邻近实体。扫描不会加载新区块。

`limit` 控制每页每种结果的数量，默认 64，最大 256。一次扫描每种结果最多保留最近的 256 条，`resultLimitReached` 为 `true` 时，剩余结果不在本次快照内。只有 `nextPageToken` 非空时才有下一页。空字符串表示分页结束，不要把空字符串再次作为 `pageToken` 调用，否则会开始一次新扫描。需要继续读取当前快照时，把非空 `nextPageToken` 原样作为 `pageToken` 传入，并保持身体、维度、半径、预算和筛选条件不变。分页快照最多保留 60 秒，服务器至多保留 128 个分页游标。游标失效后重新扫描即可。

`blockCoverage` 和 `entityCoverage` 分别说明对应种类的搜索范围。`COMPLETE` 表示范围已完整检查；`PARTIAL` 表示候选预算耗尽、结果总量达到上限或搜索区域有未加载区块；`NOT_REQUESTED` 表示调用没有请求这一种类；`UNKNOWN` 表示旧版或第三方提供方没有给出覆盖信息。旧提供方的 `UNKNOWN` 应按可能漏项处理。

`mayOmitCloserResults` 表示扫描是否可能漏掉比已返回结果更近的匹配项。方块位置按距离优先检查，因此方块预算耗尽本身不会漏掉更近位置；若扫描区域含未加载区块，仍可能漏掉更近方块。实体候选按游戏空间索引顺序收集，实体预算耗尽时可能漏掉更近实体。结果按距离排序只保证已发现的命中有序。`resultLimitReached` 单独表示快照达到结果总量上限，不代表更近结果被漏掉。对 `UNKNOWN` 覆盖信息应保守视为 `mayOmitCloserResults=true`。`NOT_REQUESTED` 不表示搜索结果为空。

覆盖不完整时，空结果不能证明整个半径内没有目标。实体的候选预算限制匹配项收集数量，不限制底层空间索引遍历的每一次检查。最大半径 16 的方块球形范围超过 8192 个候选位置，若预算已到上限，需要缩小半径才能获得完整覆盖。分页读取的是同一快照，覆盖状态不会随页改变。

`origin` 和 `capturedAtMillis` 由扫描提供方提供。兼容旧结果构造方式的提供方可能没有 `origin`，此时不要把缺少的原点当作坐标 `(0,0,0)`。

## 调用示例

```json
{"id":"minecraft:entity.scan","args":{"body":"worker-1","radius":8,"limit":32,"candidateBudget":4096,"blocks":"#minecraft:logs","entities":"minecraft:villager"}}
```

续页时仅在上一页的 `nextPageToken` 非空时调用，并保持身体、维度、半径、预算和筛选条件不变。分页继续读取同一份快照。

```json
{"id":"minecraft:entity.scan","args":{"body":"worker-1","radius":16,"limit":32,"candidateBudget":8192,"blocks":"#minecraft:logs","entities":"minecraft:villager","pageToken":"6f9619ff-8b86-d011-b42d-00cf4fc964ff"}}
```

## 返回示例

```json
{"ok":true,"result":{"blocks":[{"blockId":"minecraft:oak_log","dimension":"minecraft:overworld","x":118,"y":64,"z":-30,"distance":2.1}],"entities":[],"blockCoverage":{"status":"COMPLETE","candidatesExamined":2109,"candidateBudget":4096,"candidateBudgetReached":false,"resultLimitReached":false,"unloadedAreaSkipped":false,"mayOmitCloserResults":false},"entityCoverage":{"status":"NOT_REQUESTED","candidatesExamined":0,"candidateBudget":0,"candidateBudgetReached":false,"resultLimitReached":false,"unloadedAreaSkipped":false,"mayOmitCloserResults":false},"nextPageToken":"","origin":{"dimension":"minecraft:overworld","x":120.5,"y":64.0,"z":-28.5},"capturedAtMillis":1730000000000}}
```

使用方块坐标执行动作，使用实体结果中的 `entityId` 指定目标。若覆盖为 `PARTIAL`，空结果不能证明整个半径内没有目标。可缩小半径或在新扫描中提高候选预算。分页只读取已扫描的快照，不会重新扫描世界。
