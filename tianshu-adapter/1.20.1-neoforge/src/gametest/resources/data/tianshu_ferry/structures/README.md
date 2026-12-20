# Game-side test fixtures

Each template places a 3×3 stone platform at GameTest Y=1. Actors stand at Y=2.
GameTest uses the template size to space concurrent tests and enclose them with barriers.
Use `plaza` (22×8×22) for interactions, `movement` (17×9×13) for movement courses, and
`long_route` (41×9×13) for the long detour. `navigation` (17×9×13) is kept for a course that no
current test references. Dimensions are X×Y×Z.

The platform is deliberately trivial: a test that needs a chest, a crafting table or a furnace
places those itself, so the fixture never becomes a hidden part of what a test proves.

To change a fixture, save it in game with a structure block and copy the gzipped `.nbt` here.
This line reads `data/tianshu_ferry/structures/<name>.nbt`, and `DataVersion` 3465 is what it
writes today. It reads each block's `pos` with `getList("pos", 3)`, so the field must be a list of
three integers (`TAG_List<TAG_Int>`); an integer array decodes to an empty list and the block is
dropped. `size` is a list of integers in every version.

The platform sits at template `y=0`, because the GameTest structure block adds its one-block
offset: `y=0` lands on GameTest Y=1 (the floor the tests stand on), while `y=1` lands on Y=2 and
puts stone where a test expects air.

## The plaza size is not cosmetic

`GameTestServer` lays instances out with `new StructureGridSpawner(pos, 8, false)`, which advances
each instance by **`sizeX + 5` along x and `sizeZ + 6` along z**. All tests in a batch run side by
side in the same world.

The plaza used to be 3×4×3, so the next instance sat 8 blocks away while the carrier tests build
floors and walls up to 12 blocks out from their own corner. The workspaces overlapped: a wall
raised by the test next door could land in the middle of somebody's floor. At 22×8×22 the
instance corners are 27 / 28 blocks apart and every workspace is its own.

If you shrink the plaza, keep that rule: **the box must cover the largest area any test writes
into, plus the 5 / 6 block advances**, otherwise tests start failing each other's assertions
depending on what ran next door.
