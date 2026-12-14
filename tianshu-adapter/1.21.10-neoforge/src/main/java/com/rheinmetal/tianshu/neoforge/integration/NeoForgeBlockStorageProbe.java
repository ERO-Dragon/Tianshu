package com.rheinmetal.tianshu.neoforge.integration;

import com.rheinmetal.tianshu.api.game.EnergyView;
import com.rheinmetal.tianshu.api.game.FluidTankView;
import com.rheinmetal.tianshu.mc.tool.BlockStorageProbe;
import com.rheinmetal.tianshu.mc.tool.ItemStore;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.transfer.ResourceHandler;
import net.neoforged.neoforge.transfer.energy.EnergyHandler;
import net.neoforged.neoforge.transfer.fluid.FluidResource;
import net.neoforged.neoforge.transfer.item.ItemResource;

import java.util.ArrayList;
import java.util.List;

/**
 * NeoForge's half of the block read: item, fluid and energy storage through the capability system.
 *
 * <p>The capability is asked for with no side, which NeoForge treats as "the null side" — the answer a machine gives
 * when a player looks at it in a GUI rather than through a particular face. A machine that only exposes one face still
 * answers that way, and a machine that exposes nothing answers nothing.</p>
 *
 * <p>21.10 replaced the three separate handler interfaces with the transfer API: items and fluids arrive as a
 * {@link ResourceHandler} of resources, energy as an {@link EnergyHandler}. The capability names moved with them, from
 * {@code Capabilities.ItemHandler} and friends to the nested {@link Capabilities.Item}, {@link Capabilities.Fluid} and
 * {@link Capabilities.Energy}.</p>
 */
public final class NeoForgeBlockStorageProbe implements BlockStorageProbe {

    @Override
    public ItemStore items(ServerLevel level, BlockPos pos) {
        ResourceHandler<ItemResource> handler = level.getCapability(Capabilities.Item.BLOCK, pos, null);
        return handler == null ? null : new NeoForgeItemStore(handler);
    }

    @Override
    public List<FluidTankView> fluids(ServerLevel level, BlockPos pos) {
        ResourceHandler<FluidResource> handler = level.getCapability(Capabilities.Fluid.BLOCK, pos, null);
        if (handler == null) {
            return List.of();
        }
        List<FluidTankView> tanks = new ArrayList<>();
        int tankCount = handler.size();
        for (int tank = 0; tank < tankCount; tank++) {
            FluidResource fluid = handler.getResource(tank);
            if (fluid == null || fluid.isEmpty()) {
                continue;
            }
            ResourceLocation id = BuiltInRegistries.FLUID.getKey(fluid.getFluid());
            tanks.add(new FluidTankView(tank, id == null ? "" : id.toString(),
                    handler.getAmountAsInt(tank), handler.getCapacityAsInt(tank, fluid)));
        }
        return tanks;
    }

    @Override
    public EnergyView energy(ServerLevel level, BlockPos pos) {
        EnergyHandler storage = level.getCapability(Capabilities.Energy.BLOCK, pos, null);
        if (storage == null) {
            return EnergyView.EMPTY;
        }
        int capacity = Math.max(0, storage.getCapacityAsInt());
        int stored = Math.clamp(storage.getAmountAsInt(), 0, capacity);
        return new EnergyView(stored, capacity);
    }
}
