# Game-side test fixtures

`data/tianshu_ferry/structures/plaza.nbt` is the default board for `src/gametest/java`:
a 3×3 stone platform at the bottom of a 22×8×22 box. Actors stand at Y=2 (the platform top is
GameTest Y=1). It is a binary, gzipped NBT structure template — the only shape
`StructureTemplateManager` loads from `data/<namespace>/structures/<name>.nbt` (SNBT is not read
from this path, which is why a readable copy is not kept here).

The movement and long-route fixtures use the same platform in 17×9×13 and 41×9×13 boxes.
Tests place their own chests, crafting tables and furnaces, so the fixture never becomes a hidden
part of what a test proves.

## The size is not cosmetic

`GameTestServer` lays the instances out with `new StructureGridSpawner(pos, 8, false)`, and that
spawner advances each instance by **`sizeX + 5` blocks along x and `sizeZ + 6` along z**. All tests
in a batch run side by side in the same world.

So the box has to be at least as large as the workspace a test builds. This fixture used to be
3×4×3: the next instance sat 8 blocks away while the carrier tests here build floors and walls up
to 12 blocks out from their own corner. The workspaces overlapped — a wall raised by the test next
door could land in the middle of somebody's floor, and route/placement assertions could fail
depending on what ran next door. At 22×8×22 the instance corners are 27 / 28 blocks apart and every
workspace is its own.

If you shrink this fixture, keep that rule: **the box must cover the largest area any test writes
into, plus the 5 / 6 block advances**, otherwise tests start failing each other's assertions
depending on what ran next door.

## Encoding and height

This file was saved once with every `blocks[].pos` as a `TAG_Int_Array`. This line reads the field with
`getList("pos", 3)`, so an integer array comes back as an empty list — the nine blocks were silently
dropped and the board was effectively empty. The positions are now `TAG_List<TAG_Int>` and the
platform sits at template `y=0`, which lands on GameTest Y=1 (the structure block adds its one-block
offset). An integer array, and a platform one block higher, both change what the tests stand on.

## Regenerating

Write the structure you want in game, save it with a structure block, and copy the `.nbt` over this
one — a structure block save produces exactly this format, which keeps the fixture regenerable by
hand rather than by a bespoke generator that has to be maintained. The size can also be changed
without touching the contents: the NBT root only needs `size`, `palette`, `blocks` and `entities`
(`DataVersion` 3700 for this line).

Encode `size` and every `blocks[].pos` as a list of three integers (`TAG_List<TAG_Int>`), never as an
integer array: an array is read back as an empty list, which gives the template zero dimensions and
makes the runner wait for chunks the setup never forced.
