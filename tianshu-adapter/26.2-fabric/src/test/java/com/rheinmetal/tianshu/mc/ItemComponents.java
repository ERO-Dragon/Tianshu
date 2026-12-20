package com.rheinmetal.tianshu.mc;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

import java.util.Map;

/**
 * Binds the item components a bare JVM test needs, because 26.x binds them from data.
 *
 * <p>Up to 1.21.11 an {@code Item} owned its default component map and an {@code ItemStack} could be built as soon as
 * the built-in registries were frozen. The 26.x line moved that map onto the item's registry holder and applies it
 * through {@code DataComponentInitializers}, whose entries consult <em>dynamic</em> registries — the one that fails
 * first asks for the {@code minecraft:is_fire} damage-type tag, which only exists once a data pack has been loaded.
 * A unit test that calls {@code SharedConstants.tryDetectVersion()} and {@code Bootstrap.bootStrap()} therefore has no
 * item components at all: {@code new ItemStack(Items.STONE).getMaxStackSize()} answers 1, which silently changes what
 * the inventory arithmetic under test does.</p>
 *
 * <p>This fixture binds the one component that arithmetic reads — the max stack size — with the values those items
 * declare in vanilla. It is deliberately a short explicit list instead of a loop over the registry: a test that grows
 * to need another item has to say so here, and a wrong value is then a line to read rather than a silence. A full data
 * load is the only way to get the real maps, and that belongs to a game test, not to this bench.</p>
 */
public final class ItemComponents {

    /** The max stack size each item the settlement tests touch actually declares. */
    private static final Map<Item, Integer> MAX_STACK_SIZES = Map.of(
            Items.STONE, 64,
            Items.DIRT, 64,
            Items.OAK_LOG, 64,
            Items.OAK_PLANKS, 64,
            Items.BIRCH_PLANKS, 64,
            Items.BUCKET, 16,
            Items.CAKE, 1,
            Items.MILK_BUCKET, 1
    );

    /**
     * Binds the listed items' components. Call after {@code Bootstrap.bootStrap()}, before building any stack.
     *
     * <p>A bound item keeps the binding for the JVM's lifetime, so calling this twice is harmless.</p>
     */
    public static void bind() {
        MAX_STACK_SIZES.forEach((item, maxStackSize) -> {
            if (item.builtInRegistryHolder().areComponentsBound()) {
                return;
            }
            item.builtInRegistryHolder().bindComponents(net.minecraft.core.component.DataComponentMap.builder()
                    .set(net.minecraft.core.component.DataComponents.MAX_STACK_SIZE, maxStackSize)
                    .build());
        });
    }

    private ItemComponents() {
    }
}
