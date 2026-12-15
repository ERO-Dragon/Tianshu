# minecraft:world.info

读取玩家所在位置的世界信息。

## 调用示例

```json
{"id":"minecraft:world.info","args":{}}
```

## 返回示例

```json
{"ok":true,"result":{"dimension":"minecraft:overworld","dimensionType":"minecraft:overworld","biome":"minecraft:plains","dayTime":76200,"dayNumber":3,"daylight":true,"weather":"clear","difficulty":"normal","lightLevel":15,"playerCount":2,"message":"read"}}
```

`dayTime` 是累计刻数，日内时间取 `dayTime % 24000`。26.1.x 按所在维度的默认时钟读取，无时钟时返回 0。位置亮度读 `lightLevel`。
