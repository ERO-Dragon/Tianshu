# Game-side test fixture

`plaza.nbt` contains a 3×3 stone floor at y = 0 in a 41×9×22 test volume.
Tests add their own blocks and entities above it. The long route extends to x = 40.
Jump tests need headroom above the platform at y = 4.

The test runner uses the template dimensions to space neighboring cases and enclose
them with barriers. Keep every block a test writes inside those bounds. Save the
template as compressed NBT with a structure block. Both `size` and each block's
`pos` use lists of three integers in x, y, z order.
