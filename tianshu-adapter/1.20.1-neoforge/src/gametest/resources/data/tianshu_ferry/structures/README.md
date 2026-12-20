# Game-side test fixtures

Each template places a 3×3 stone platform at GameTest Y=1. Actors stand at Y=2.
GameTest uses the template size to space concurrent tests and enclose them with barriers.
Use `plaza` (3×4×3) for interactions, `movement` (17×9×13) for movement courses, and
`long_route` (41×9×13) for the long detour. Dimensions are X×Y×Z.

The platform is deliberately trivial: a test that needs a chest, a crafting table or a furnace
places those itself, so the fixture never becomes a hidden part of what a test proves.

To change a fixture, save it in game with a structure block and copy the gzipped `.nbt` here.
This line reads `data/tianshu_ferry/structures/<name>.nbt`, and `DataVersion` 3465 is what it
writes today. It expects each block's `pos` as an integer array (`TAG_Int_Array`); a list of
integers decodes to zero coordinates, which leaves GameTest waiting on an adjacent chunk when a
row or column starts at a chunk boundary. `size` is a list of integers in every version.
