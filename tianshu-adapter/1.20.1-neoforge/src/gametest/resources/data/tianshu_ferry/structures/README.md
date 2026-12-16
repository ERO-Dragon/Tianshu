# Game-side test fixtures

The fixtures share a flat 3×3 stone platform. GameTest uses each template's declared bounds
to clear terrain and separate neighbouring tests before Java builds the scenario.

| Template | Reserved space (X × Y × Z) | Use |
| --- | --- | --- |
| `plaza.nbt` | 3 × 3 × 3 | Local interactions |
| `navigation.nbt` | 17 × 9 × 13 | Movement, obstacles and short routes |
| `long_route.nbt` | 41 × 9 × 13 | Long route around a wall |

Each file is a binary, gzipped NBT structure template — the only shape
`StructureTemplateManager` loads from `data/<namespace>/structures/<name>.nbt` (SNBT is not read
from this path, which is why a readable copy is not kept here).

The platform is deliberately trivial: a test that needs a chest, a crafting table or a furnace
places those itself, so the fixture never becomes a hidden part of what a test proves.

Minecraft 1.20.1 reads `size` and each block's `pos` as lists of three integers (`TAG_List` of
`TAG_Int`). It reads an integer array as an empty list. A zero-sized template can leave GameTest
waiting for an adjacent chunk when a row or column starts at a chunk boundary.

To change it, write the structure you want in game, save it with a structure block, and copy the
`.nbt` over this one. A structure block save produces exactly this format, which keeps the fixture
regenerable by hand rather than by a bespoke generator that has to be maintained.
