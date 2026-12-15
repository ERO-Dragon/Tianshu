package com.rheinmetal.tianshu.neoforge.mixin;

import com.rheinmetal.tianshu.neoforge.server.GameFactCollector;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** NeoForge fires its cancellable break event before removal. Even destroyBlock can return true on a failed removal. */
@Mixin(ServerPlayerGameMode.class)
abstract class BlockRemovalMixin {
    @Shadow @Final protected ServerPlayer player;

    @Inject(method = "removeBlock", at = @At("RETURN"))
    private void tianshu$afterRemoval(BlockPos pos, BlockState state, boolean canHarvest, ItemStack tool,
                                      CallbackInfoReturnable<Boolean> result) {
        if (result.getReturnValueZ() && !state.isAir()) {
            GameFactCollector.INSTANCE.onBlockBroken(player, state);
        }
    }
}
