package com.rheinmetal.tianshu.fabric.mixin;

import com.rheinmetal.tianshu.fabric.FabricGameFactCollector;
import net.minecraft.advancements.triggers.CriteriaTriggers;
import net.minecraft.advancements.triggers.ItemUsedOnLocationTrigger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Vanilla supplies the final position for either hand once the block has been placed. */
@Mixin(ItemUsedOnLocationTrigger.class)
abstract class BlockPlacementMixin {
    @Inject(method = "trigger(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/world/item/ItemInstance;)V", at = @At("HEAD"))
    private void tianshu$onPlacement(ServerPlayer player, BlockPos pos, ItemInstance stack, CallbackInfo callback) {
        // Buckets and flint and steel also use PLACED_BLOCK, including when waterlogging an existing block.
        if ((Object) this == CriteriaTriggers.PLACED_BLOCK && stack.typeHolder().value() instanceof BlockItem) {
            FabricGameFactCollector.INSTANCE.onBlockPlaced(player, player.level().getBlockState(pos));
        }
    }
}
