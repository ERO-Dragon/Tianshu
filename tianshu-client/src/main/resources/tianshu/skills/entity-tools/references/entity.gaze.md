# minecraft:entity.gaze

从身体眼睛位置沿当前朝向做一次只读视线查询，返回第一个命中的方块或可选取实体。它回答“身体现在正看着什么”，不会改变朝向。方块遮挡其后的实体，身体自身不会作为命中目标。方块命中同时提供 `blockCoordinates` 整数坐标，可直接交给挖掘等方块动作；`position` 是射线与目标表面的精确命中点。

`maxDistance` 默认 16 格，最大 32 格。查询只使用已加载区块，不会为射线加载区块。如果射线在命中前进入未加载区块，工具返回 `UNAVAILABLE`，需要在目标前方缩短距离或等待区块加载。查询使用覆盖射线的外接盒并向外扩展 1 格寻找候选，再精确筛选与射线相交的可选取实体。若实际相交的实体超过 8192 个，无法在有界查询内确认最近命中时会返回 `UNAVAILABLE`，可缩短距离后重试。结果带有 `capturedAtMillis`，作为视线采样时间，`0` 表示提供方没有提供时间。命中结果包含目标种类、目标 ID、命中位置和从眼睛到命中点的距离；`targetType` 仅用于实体命中。若命中已确认但平台无法解析注册 ID，`targetId` 为空字符串，坐标和命中种类仍有效。射线没有目标时返回 `{"hit":false,"capturedAtMillis":1730000000000}`。身体提供方不支持视线查询时也会明确返回 `UNAVAILABLE`，不会伪装成未命中。

## 调用示例

```json
{"id":"minecraft:entity.gaze","args":{"body":"worker-1","maxDistance":16}}
```

## 返回示例

```json
{"ok":true,"result":{"hit":true,"target":{"kind":"BLOCK","targetId":"minecraft:oak_log","targetType":"","position":{"dimension":"minecraft:overworld","x":118.5,"y":65.2,"z":-29.0},"distance":3.0,"blockCoordinates":{"x":118,"y":65,"z":-30}},"capturedAtMillis":1730000000000}}
```
