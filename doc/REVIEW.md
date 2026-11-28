# 舟楫审查

> 只放**还没解决**和**还没议定**的事，一条一行；修掉或议定就删行，历史在 git 里。怎么跑见 [验收](验收.md)，契约见 [智能体能力中心](智能体能力中心.md)。
> 已经验过的结论不在这里复述——那是 [验收](验收.md) §4 的职责。

## 目录

- [1. 待实机复验](#1-待实机复验)
- [2. 未解](#2-未解)
- [3. 待议](#3-待议)
- [4. 本轮验收修掉的问题](#4-本轮验收修掉的问题)

## 1. 待实机复验

| id | 已处理 | 待验证 |
|---|---|---|
| `INV-1` | 背包填到 18 个非空槽位时，`minecraft:inventory.inspect` 同一时刻报回 18 项、`itemId` 与界面一致（见[验收](验收.md) §4.1）。 | 反向分支未覆盖：没有本地玩家时应回 `UNAVAILABLE`，本机只有一个玩家会话，验不到。 |
| `OWN-1` | 客户端驱动和释放 NPC 均核对模组及申请人 UUID；换模组的拒绝已在 2026-11-27 实机复核（`body.controller.mismatch`，坐标不变）。 | 重开前后的归属核对：`ACC-BDY-8` 用无申请人身份生成，只核对了 bodyId 与朝向；还缺“带申请人 UUID 的身体重开后 bodyId、归属模组、申请人都不变，且归属模组可驱动、其它模组被拒”这一组回执。 |
| `SRV-1` | Fabric 与 NeoForge 共用服务端动作执行器。两端已在开启动作开关的开发存档复跑，核对了天气、时间、经验和方块。 | 专用服与客户端分进程时的网络权限路径仍待复验。 |
| `LAB` | 两端开发存档均通过本轮验收，独立 GameTest 已验证 walker 在平地实际往返。 | 本轮存档缺少布场空间，尚需在有空间和材料的场地把动作序列、放置、容器和合成等跳过项同轮跑通，并实机覆盖部分备场失败后的清理。 |

## 2. 未解

### 2.1 `BDY-8` 早期存档里个别实体没进入运行世界

复验已完成：`=persist` → 保存退出 → `=persist-check` 一轮通过，`ACC-BDY-8` 报 `original carrier 60e2e14c-… retained its rotation`
（`acceptance-1795797595274.json`，`accepted=true`），记录在盘、实体在等待期内挂接，回来的是原实体而不是新造的。

仍未解释的是更早那几次：实体数据在 `entities/*.mca`、区块已加载，运行中的世界却查不到它。如再次出现，按同一 UUID
对照实体区块数据与挂接时机，并确认判定读取发生在服务端线程（验收台现在统一用 `AcceptanceEnvironment.readServer`）。

## 3. 待议

目前没有待议项：`ACT-1` 的目视那一半用户已在实机确认（看到 NPC 在世界里走路），`BLK-1` 已定为「照实回 air」并已实施（见 §4）。

### 3.3 `MOVE-2` 行走在超平坦世界里停在目标外一格却报完成

新世界（超平坦，地面 y=-60）里 `entity.move` 报了 `DONE`，但身体停在距目标 0.7～1.0 格处：用例按到达半径 0.5 判失败（`acceptance-1795850478702.json`）。已经确认的两件事：寻路把最后一格交给 `MoveControl` 后并不总能走完；`MoveResult` 报的是注册表里缓存的位置，不是它判定的位置（后者已改为直接读实体，见 `MOVE-3`）。新增证据（`acceptance-1795852508147.json`，新世界 `新的世界`，36 例已跑、30 跳过、1 无示例）：目标是 `(-1.5,-60,-6.5)`，身体停在 `(-1.139,-60,-5.628)`，即 `dx=0.36 / dz=0.87 / 距离 0.944`，`y` 完全正确；报告里唯一一条真实失败就是它。这条数据把范围收窄了两步：报的是活位置、判的也是活位置，两条 `DONE` 出口（起始快路径与每 tick 的到达判定）都要求真的落在 0.5 以内，而实际差了 0.944——所以要么判定用的 `target` 与调用方给的不是同一个值，要么动作在报完之后仍在继续推进而调用方读到的是推进后的位置。待查：`entity.move` 传给行走的 `ActorPosition` 与调用方坐标是否经过一次换算，以及 `finish` 之后应不应该立刻停掉导航与 `MoveControl`（现在只在动作关闭时才 `navigation.stop()`）。
## 4. 本轮验收修掉的问题

> 2026-11-28，**未提交**。这一节等提交并复验后删行。

| id | 现象 | 根因 | 处理 |
|---|---|---|---|
| `PORT-1` | `entity.item.use` 在服务端一等十秒不回，报告里只剩一个 `TimeoutException`，看起来像服务器卡死 | 端口把活儿丢给 `server.execute(...)` 就算完，任务本身抛异常时那个 future 再没人完成，调用方只能等自己的超时；真实异常只落进服务端日志 | 一次性计算在服务端执行器上用 `CompletableFuture.supplyAsync` 返回结果或异常。行走、挖掘和持用由 `TickAction` 管理，终止时释放资源并完成 future |
| `NET-1` | 身体放置方块时工具报失败，日志里是 `NullPointerException: Connection.channel() is null` | `GameFactCollector` 把「放置了方块」广播给每个 `ServerPlayer`，而身体是 `FakePlayer`：监听器在、Netty 通道不在，NeoForge 的 `hasChannel` 读通道时直接 NPE，挂掉了放置事件 | 新增 `neoforge/network/PlayerChannels.canReceive`：没有真实连接（含 `FakePlayer`）就是「没人可发」，事实不缓冲；事实收集器与目录通道都用它 |
| `MOVE-1` | 生存档可以请求内建身体瞬移 | 移动能力与身体原生移动方式混用 | `BodyKind` 分开声明两者。walker 原生步行，stand、marker 无原生移动方式。直接搬移受 NPC 作弊档控制 |
| `TICK-1` | 一次挖掘的回执等不到，报告里只剩超时 | `ServerTicks.fire()` 里一个任务抛异常会中止本 tick 其余任务，并把异常抛进加载器的 tick 回调；动作的 tick 循环本身也没有失败出口，抛一次就再没人完成那个 future | `fire()` 逐个任务兜住异常并报到 `SignalFailures`（队列继续排空、tick 继续跑）；挖掘、行走、持用三个 tick 循环各自把失败转成 future 的失败，调用方拿到原因而不是超时 |
| `ACT-2` | `server.time` 回 `INVALID_ARGS time must be day/noon/night/midnight/…`，`server.weather` 同样回 `INVALID_ARGS weather must be clear/rain/thunder`，可发出去的参数就是 `night`、`rain` | 两套词表各写一遍：工具的参数叫 `time`/`weather`，执行器读的却是 `value`。其余 12 条两套词表恰好同名，所以只有这两条对不上，默认安装下开关全关又一直没暴露 | 执行器改读动作自己的参数名（`time`、`weather`），与工具声明和其它 12 条统一；`ServerActionHandler` 不再有第二套名字 |
| `ACT-3` | `server.effect` 的说明写着「持续若干秒」，可传 `seconds`/`amplifier` 一律 `INVALID_ARGS` | `Spec` 只有 `required` 一份名单，`argsSchema` 与 `invoke` 都只认它，可选参数根本不存在 | `Spec` 新增 `optional`：schema 列出可选参数、`invoke` 只在调用方给了才转发（服务器保留自己的默认）；`server.effect` 声明 `seconds`/`amplifier` |
| `ACT-4` | `world.info` 在服务端天气已经改成雨之后仍报 `clear` | 读的是 `level.isRaining()`，那是**渲染用的雨量渐变**（`getRainLevel > 0.2`，要约一秒才升上来），不是世界的天气状态 | `weatherOf` 改读 `level.getLevelData()` 的存储天气；同一处也不再被渐变时序左右 |
| `ACT-5` | 打开开关跑验收时 `ACC-ACT-4` 报「这些动作没有为自己作答：`server.teleport -> NO_PERMISSION`…」 | 用例只认 `DISABLED`/`INVALID_ARGS` 两种「它自己拒绝了」，而全开会话里先拦下来的是 OP 闸门——那也是动作自己的闸门 | 三种拒绝都算「为自己作答」，并在注释里写明哪种取决于会话姿势 |
| `INV-2` | `craft.recipe` 回 `{"itemId":"minecraft:stick","count":4,"crafted":true}`，服务端背包里确实有 4 根木棍（临时探针打出 `1=4xminecraft:stick`），可玩家的背包界面上就是没有 | 服务端改完背包只 `setChanged()`，没有把变化推给拥有它的客户端：换句话说是「东西在他包里，但没人告诉他」 | 新增 `mc/tool/InventorySync.inventoryChanged(holder)`：谁改了玩家的背包就广播一次（`containerMenu` + `inventoryMenu` 的 `broadcastChanges`）。`CraftSource.settle` 与 `BlockMachineSource` 三个操作都已接上，`craft.recipe` 现在能通过客户端副本的校验 |
| `BLK-1` | `block.inspect` 读一个空气位置回 `FAILED`、`message=there is no block there`，用例要判「挖掉之后是不是空了」只能匹配这句人话 | 把「空」当成了读取失败；空是位置的事实，不是读不出来 | **产品决策（用户）**：照实回值。空位置现在回 `blockId=minecraft:air`、`items`/`fluids` 为空、`message=that position is empty`，`inspected()` 照旧为真；工具说明写清了这条。验收台里那两处「把拒绝翻译成 air」的补丁式转换随之删掉 |
| `LAB-1` | `ACC-INS-1`、`ACC-XEN-2` 突然 FAIL：`block.inspect` 说“这里没有方块” | 两条用例都假设玩家脚下一定是实心方块；验收自己的身体把那里挖空了 | 加 `ToolExercises.solidNear`，两处改成先找一块实心方块，找不到就 SKIP |
| `LAB-2` | `ACC-USE-1` 备场时 `block.inspect` 回 `RATE_LIMITED` | 备场拿玩家身份连读二十多个位置，撞上读桶 10 次/秒（限流只针对玩家与身体） | 备场与校验改成模块身份读取 |
| `LAB-3` | `ACC-USE-1` 一条用例只跑了信封：67 个工具里 58 个从没被真正调用过 | 缺「带真参数、看世界结果」的一层 | 新增 `ACC-USE-1`：采集使用 `stand`，步行使用 `walker`。按工具分别检查调用回执、审批令牌或世界状态；没有样例的工具按名字列在报告里 |
| `LAB-4` | 开发存档反复开采会耗尽可搬运的材料 | 写入型用例会改变地形 | 已议定直接使用开发世界。缺少合适地形时记录环境原因，临时身体与套件在收场时释放 |
| `LAB-5` | 备场读的是玩家那一侧的方块，动作改的是服务端那一侧的方块 | 两侧各有一份世界，用例一边挑目标一边在另一边断言 | 备场统一用 `entity.block.inspect`（服务端、身体视角）读，读和改在同一份世界上 |
| `LAB-6` | `orNotApplicable` 把任何 `FAILED` 都当 SKIP，能藏住真缺陷 | 判据写成了「不是成功就跳过」 | 只有 `NO_EFFECT`（动作跑了、没有效果）算 SKIP，并带上工具自己的说明；拒绝一律算失败 |
| `LAB-7` | `NET-1` 的 NPE 最初没被当成失败 | 同上一行：`item.use` 回 `FAILED` 也被当成「这场没有可用的东西」跳过了 | 同上；收紧后第一次运行就直接报出 `NullPointerException: Connection.channel()`，才顺着堆栈查到 `NET-1` |
| `LAB-8` | Fabric 上 `entity.mine` 连续报「25 秒没回执」，看着像挖掘卡死 | 那块地是世界被挖成花岗岩坑后身体悬空挖（vanilla 对悬空挖掘按 1/5 计速），一块要三十多秒；验收台拿查询的预算去量挖掘，把慢报成了不回 | 挖掘单独一份预算（`callSlow`，90 秒），并优先挑空手能挖的方块；证据是临时探针显示 tick 循环一直在跑（500+ tick），而不是停住 |
| `LAB-9` | `ACC-USE-1` 在两处假设「0 号槽里有东西」：`entity.item.inspect`、`item.inspect` | 身体的物品落在哪个槽由拾取决定，玩家的 0 号槽也看运气 | 两处都先读背包、取第一个非空槽；背包空就 SKIP 并说明原因 |
| `LAB-10` | 14 条 `server.*` 的效果断言只写了「有回执」 | 开关全关时它们永远 SKIP，没人注意到断言是空的 | 时间、天气、方块都读回世界（`entity.world.info` / 服务端读，避免客户端副本滞后） |
| `LAB-11` | `ACC-USE-1` 报「还有工具没有样例：`minecraft:entity.command.run`」 | 身体的命令申请那条只有工具没有例子 | 补上例子：拿到审批令牌算成功，服务器不让身体申请（`NO_PERMISSION`/`DISABLED`/`UNSUPPORTED_SIDE`）按原因 SKIP |
| `LAB-12` | 六条工具（`entity.craft`/`entity.machine`/`entity.transfer`/`container.transfer`/`block.machine`/`craft.recipe`）永远 SKIP，理由写死成「附近没有熔炉/容器/配料」 | 验收台只借世界、不造场景：没有炉子、箱子、工作台和配料，这六条没有任何可执行的分支 | 备场新增「套件」：只在会放开动作开关的会话里，用 `server.give` 备料（木板/煤/粗铁）并用 `server.setblock` 摆熔炉、箱子、工作台，仅使用空位，每次成功放置后登记清理。六条工具改成真调用 + 读回（块、格位、产物），会话不给这套能力就带上真实原因 SKIP |
| `LAB-13` | 套件一上线，`server.give` 就回 `RATE_LIMITED`，全套 SKIP | 限流只针对玩家/身体调用（写 2 次/秒），而套件与 14 条 `server.*` 都是玩家身份的写操作，一秒内连发自然被自己的闸门挡住 | `callWhileLimited`：撞上 `RATE_LIMITED` 就等一拍重试（有上限），把「自己的突发」与「平台拒绝」分开；所有 `server.*` 例子的调用都走它 |
| `LAB-14` | `craft.recipe` 的校验读客户端那份背包，刚做出来的东西还没同步过去就判失败 | 服务端改背包 → 客户端副本要等下一拍；单采样把「还没到」当成「没发生」 | 有界等待（最多六轮）再判定；随后查清了「不是没等到，而是根本不会来」，见 `INV-2` |
| `LAB-15` | 攻击样例依赖玩家所处游戏模式 | 创造玩家免疫伤害 | 给攻击用例单独分配可受伤的活体目标，回执后释放，免去切换玩家模式 |
| `LAB-16` | `entity.machine` 报「箱子没给身体任何煤」，回执却是 `UNSUPPORTED_ACTOR: 这是玩家侧工具，agent 驱动身体要用身体侧工具` | 身体侧用例里用 agent 身份调了玩家侧工具 `container.transfer` | 新增 `playerCall`：玩家侧工具以**玩家本人**身份、在客户端侧调用；`entity.craft`/`entity.machine` 的取料链路都改走它 |
| `LAB-17` | 上一步之后又撞两堵墙：`container.transfer` 回 `RATE_LIMITED`，往已有东西的格子里塞也塞不进去；`takeFromChest` 一次只拿 1 个，身体凑不够 2 块木板做木棍 | 玩家侧写操作有 2 次/秒的限流；箱子里哪个格子空着是世界的状态，不能假设；取料数量按「拿到为止」而不是「够用为止」 | `playerCall` 等限流；`fillChest` 依次试前几个格子直到真的塞进去；`takeFromChest(…, 需要的数量, …)` 按缺口连续取，直到身体持有足够数量。`entity.machine` 与 `entity.craft` 因此都能真跑 |

### 4.1 工具实测覆盖

以下为整改前的报告。计数按当时的样例断言统计。时间、天气、方块有独立读回，经验、生成、清除只检查回执，命令只走申请阶段。

| 会话 | 结果 |
|---|---|
| **默认安装**（开关全关、`autonomy.ceiling=conservative`、`npc.ceiling=survival`），`acceptance-1795840207808.json` | `accepted=true`，**44/67** 个样例通过；其余按原因 SKIP（14 条 `server.*` 与 `command.run` 是 `DISABLED`，六条要炉子/箱子/配料的工具本会话没法搭场景） |
| **全开安装**（14 个动作开关全开、`autonomy.ceiling=full`、`npc.ceiling=cheat`），`acceptance-1795840280220.json` | `accepted=true`，**67/67** 个样例通过，**0 条 SKIP**（唯一不计的是验收台自己的参考工作流 `tianshu_lab:workflow.gather`） |

全开会话已经没有 SKIP；默认安装的 SKIP 全部是「这个会话没开那个开关」或「这个存档没那种方块」。
Fabric 默认安装（`acceptance-1795840370008.json`，`accepted=true`）：**37/67**，比 NeoForge 少，因为那个存档已被挖成
花岗岩坑：附近没有空手能搬的方块，物品类用例（`place.line`、`place`、`drop`、`give`、`item.inspect`…）按原因 SKIP。

历史报告中通过样例的 67 条（全开会话）：
`entity.status/list/inventory/item.inspect/inspect/block.inspect/scan/craft.available/world.info/world.locate/world.survey`、
`entity.look/move/mine/pickup/equip/place/place.line/drop/give/sequence/item.use/use/interact/craft/transfer/machine/attack/command.run`、
`block.inspect/interact/machine`、`container.transfer`、`craft.recipe`、`world.info/locate/survey`、`inventory.inspect`、`item.inspect`、
`capability.read`、`client.pack.list/set`、`client.audio.list/set`、`recipe/loot/tag.query`、`server.say`、
`server.time/weather/gamemode/give/broadcast/effect/xp/difficulty/gamerule/spawn_entity/setblock/teleport/enchant/kill`、
`tianshu_lab:summon_body/release_body`。
