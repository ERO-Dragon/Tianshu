# Game-side test fixtures

Each template places a 3×3 stone platform at relative Y=0. The surface is at Y=1.
GameTest uses the template size to space concurrent tests and enclose them with barriers.
Use `plaza` (41×9×22) for general tests, `movement` (17×9×13) for movement courses and gaze tests, and
`long_route` (41×9×13) for the long detour. Dimensions are X×Y×Z.

The platform is deliberately trivial: a test that needs a chest, a crafting table or a furnace
places those itself, so the fixture never becomes a hidden part of what a test proves.

To change a fixture, save it in game with a structure block and copy the gzipped `.nbt` here.
The templates store `size` and block `pos` as lists of integers (TAG_List of TAG_Int).
