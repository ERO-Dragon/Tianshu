# 1.21.2 与 1.21.1 的产品差异

只记用户/模块作者能察觉的差异。1.21.2 这一线（`1.21.2-1.21.4-common` 共享层 + `1.21.2-neoforge` /
`1.21.2-fabric` 平台层）与 1.21.1 的功能面一致：工具集、事件、承载体、HUD 全都在。

## 环境

| 项 | 1.21.2 |
|---|---|
| NeoForge | 21.2.1-beta |
| Fabric Loader / API | 0.16.14 / 0.106.1+1.21.2 |
| Parchment | 无。1.21.2 没有对应的 parchment 构建，用 Mojang 官方名（只影响源码里的参数名，不影响行为） |

## 行为差异

- **进食事件**：1.21.2 取消了 `Player#eat`，完成进食挂在物品的 `Consumable` 组件上。`eat_food` 仍只对
  食物触发（看 `DataComponents.FOOD`），药水等其它 consumable 不算。
- **着色器**：程序改为数据驱动，注册回调被上游删掉。程序资产需要同时存在于 `shaders/core/`（1.21.1 及更早）
  与 `shaders/`（1.21.2 起）；映迹已经两套都铺，一个 jar 通吃两条线。缺程序时平台报一次
  `HUD_PROGRAM_UNAVAILABLE`（WARN），不再静默。
- **实体渲染**：绘制改为状态驱动，渲染器拿到的是 `EntityRenderState` 而不是实体。外观替换钩子行为不变
  （内容模组仍可顶替承载体渲染），平台自己没有接过渲染职责：`human` 走原版玩家渲染器，自定义承载体
  仍是"默认外观占位 + 可被顶替"。
- **配方**：`Recipe#getResultItem` 取消，改用 `RecipeDisplay` / `assemble`；列表查询走 `getRecipes()`，
  配料走 `placementInfo().ingredients()`。`craft.recipe` / `block.machine` 在 1.21.2 上照常注册。
- **燃料判定**：`AbstractFurnaceBlockEntity.getFuel()` 取消，改用 `level.fuelValues().isFuel(stack)`。
- **交互返回值**：`Item.use` 返回 `InteractionResult`，`InteractionResultHolder` 取消。
- **其它签名**：`EntityType.create(Level, EntitySpawnReason)`、`Builder.build(ResourceKey)`、
  `Entity.kill(ServerLevel)`、`LivingEntity.hurtServer(ServerLevel, …)`、`Minecraft.getToastManager()`、
  `GuiGraphics.blit(RenderType::guiTextured, …)`、`RenderSystem.clear(int)`。

## 验证状态

编译 ✓ / 单测 neoforge 100 例、fabric 90 例 ✓ / 13 条门禁 ✓ / `runGameTestServer` 37/37 ✓。
客户端实机验收待做。