# minecraft:entity.world.info

读取身体所在位置的世界信息。

## 调用

```json
{"id":"minecraft:entity.world.info","args":{"body":"worker-1"}}
```

## 返回

```json
{"ok":true,"result":{"dimension":"minecraft:overworld","dimensionType":"minecraft:overworld","biome":"minecraft:plains","dayTime":76200,"dayNumber":3,"daylight":true,"weather":"clear","difficulty":"normal","lightLevel":15,"playerCount":2,"message":"read"},"durationMs":2}
```

`dayTime` 是累计刻数，日内时间取 `dayTime % 24000`。26.1.x 按身体所在维度的默认时钟读取，无时钟时返回 0。读取失败时用 `entity.list` 确认身体仍在世界中。
