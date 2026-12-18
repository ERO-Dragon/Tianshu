package com.rheinmetal.tianshu.api.game;

/**
 * One block before and after an action.
 *
 * <p>Both halves are reported because either one alone is a guess: "the block is now air" does not say whether it was
 * broken or never there, and "it was oak_log" does not say what happened to it.</p>
 *
 * <p>Both halves are block <em>states</em>, not block ids: {@code minecraft:oak_log[axis=y]},
 * {@code minecraft:oak_door[half=lower,open=true]}. An interaction that opened a door or flipped a lever leaves the same
 * block in a different state, and an id-only comparison would report that as nothing happening. A block without
 * properties is just its id, so {@code minecraft:air} needs no suffix.</p>
 */
public record BlockChange(int x, int y, int z, String before, String after) {

    public BlockChange {
        before = before == null ? "" : before;
        after = after == null ? "" : after;
    }

    /** True when the block is in a different state than it was. */
    public boolean changed() {
        return !before.equals(after);
    }

    /** True when the action left air behind, which is what breaking a block looks like. */
    public boolean becameAir() {
        return "minecraft:air".equals(after) || after.endsWith(":air");
    }
}
