# minecraft:entity.move

将身体移动到指定维度内的精确坐标（世界坐标，不是方块编号：站在某一格里就传那一格的中心，即 b+0.5）。

## 调用示例

```json
{"id":"minecraft:entity.move","args":{"body":"worker-1","x":118.5,"y":64,"z":-30.5,"mode":"walk"}}
```

## 返回示例

```json
{"ok":true,"result":{"outcome":"DONE","detail":"walked","position":{"dimension":"minecraft:overworld","x":118.5,"y":64,"z":-30.5},"report":{"subject":"BODY","outcome":"DONE","attribution":"PARTIAL","detail":"walked","gained":[],"lost":[],"drops":[],"blocks":[],"changed":true}}}
```

省略 `mode` 时使用 `any`。生存档可用的原生移动方式见 `entity.list` 的 `nativeMovementModes`，额外移动方式需要作弊档。指定步行用 `walk`。

工具等待上限为 35 秒。成功时用 `position` 核对落点。步行失败后，如有 `report.body`，可用它核对当前位置与血量，再检查维度和路径。

若等待上限到了而动作仍未结束，回 `TIMEOUT` 且 `unconfirmed=true`，此时动作仍可能执行。服务端缓存该调用期间，可在同一连接上使用相同 `requestId` 获取原结果。断线或缓存过期后，同一 ID 可能重新执行。先查询身体位置，再决定是否重试。
