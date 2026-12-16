package com.rheinmetal.tianshu.neoforge.integration;

import com.rheinmetal.tianshu.api.game.EnergyView;
import com.rheinmetal.tianshu.api.game.FluidTankView;
import com.rheinmetal.tianshu.mc.tool.BlockStorageProbe;
import com.rheinmetal.tianshu.mc.tool.ItemStore;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.energy.IEnergyStorage;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;

import java.util.ArrayList;
import java.util.List;

/**
 * Forge 47's half of the block read: item handlers, fluid handlers and energy storage through the capability system.
 *
 * <p>The capability is asked for with no side, which this generation treats as "the null side" — the answer a machine
 * gives when a player looks at it in a GUI rather than through a particular face. A machine that only exposes one face
 * still answers that way, and a machine that exposes nothing answers nothing.</p>
 *
 * <p>Where the 1.20.4 line asks the level, this generation asks the block entity: a block-level capability lookup is
 * the NeoForge 20.2+ addition, and here the provider is always the block entity itself. A block without one therefore
 * holds nothing a tool can read.</p>
 */
public final class NeoForgeBlockStorageProbe implements BlockStorageProbe {

    @Override
    public ItemStore items(ServerLevel level, BlockPos pos) {
        IItemHandler handler = capability(level, pos, ForgeCapabilities.ITEM_HANDLER);
        return handler == null ? null : new NeoForgeItemStore(handler);
    }

    @Override
    public List<FluidTankView> fluids(ServerLevel level, BlockPos pos) {
        IFluidHandler handler = capability(level, pos, ForgeCapabilities.FLUID_HANDLER);
        if (handler == null) {
            return List.of();
        }
        List<FluidTankView> tanks = new ArrayList<>();
        int tankCount = handler.getTanks();
        for (int tank = 0; tank < tankCount; tank++) {
            FluidStack fluid = handler.getFluidInTank(tank);
            if (fluid.isEmpty()) {
                continue;
            }
            ResourceLocation id = BuiltInRegistries.FLUID.getKey(fluid.getFluid());
            tanks.add(new FluidTankView(tank, id == null ? "" : id.toString(),
                    fluid.getAmount(), handler.getTankCapacity(tank)));
        }
        return tanks;
    }

    @Override
    public EnergyView energy(ServerLevel level, BlockPos pos) {
        IEnergyStorage storage = capability(level, pos, ForgeCapabilities.ENERGY);
        if (storage == null) {
            return EnergyView.EMPTY;
        }
        int capacity = Math.max(0, storage.getMaxEnergyStored());
        int stored = Mth.clamp(storage.getEnergyStored(), 0, capacity);
        return new EnergyView(stored, capacity);
    }

    /** The block entity's answer for one capability, or {@code null} when there is no block entity to ask. */
    private static <T> T capability(ServerLevel level, BlockPos pos, Capability<T> capability) {
        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity == null || capability == null) {
            return null;
        }
        return blockEntity.getCapability(capability).resolve().orElse(null);
    }
}
