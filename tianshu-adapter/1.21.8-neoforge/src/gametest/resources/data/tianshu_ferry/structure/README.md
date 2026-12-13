# Game-side test fixtures

`data/tianshu_ferry/structure/plaza.nbt` is the board every test in `src/gametest/java` stands on:
a 3×3 stone slab at the bottom (y = 0) of a 22×8×22 box, with air above it. It is a binary, gzipped NBT structure template —
the only shape `StructureTemplateManager` loads from `data/<namespace>/structure/<name>.nbt` (SNBT is
not read from this path, which is why a readable copy is not kept here).

The slab sits on the bottom layer on purpose: a test that builds its own floor at a relative y does so in open air, and a body it spawns above that floor has room to walk instead of being embedded in stone — a slab placed higher up pins every test that spawns near the origin inside a block.\n\nThe platform is deliberately trivial: a test that needs a chest, a crafting table or a furnace
places those itself, so the fixture never becomes a hidden part of what a test proves.

## The size is not cosmetic

`GameTestServer` lays the instances out with `new StructureGridSpawner(pos, 8, false)`, and that
spawner advances each instance by **`sizeX + 5` blocks along x and `sizeZ + 6` along z**. All tests
of a module run in one batch, side by side, in the same world.

So the box has to be at least as large as the workspace a test builds. It was 3×3×3, which put the
next instance 8 blocks away while the tests here build floors and walls up to 12 blocks out from
their own corner: the workspaces overlapped, a wall raised by the test next door landed in the
middle of somebody's floor, and `aRouteComesBackAsStraightLines` answered "no route" every few runs.
At 22×8×22 the instance corners are 27 / 28 blocks apart and every workspace is its own.

If you shrink this fixture, keep that rule: **the box must cover the largest area any test writes
into, plus the 5 / 6 block advances**, otherwise tests start failing each other's assertions
depending on what ran next door.

## Regenerating

Write the structure you want in game, save it with a structure block, and copy the `.nbt` over this
one — a structure block save produces exactly this format, which keeps the fixture regenerable by
hand rather than by a bespoke generator that has to be maintained. The size can also be changed
without touching the contents: the NBT root only needs `size`, `palette`, `blocks` and `entities`
(`DataVersion` 3955 for this line).