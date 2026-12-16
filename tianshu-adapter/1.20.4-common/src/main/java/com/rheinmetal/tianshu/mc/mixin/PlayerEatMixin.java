package com.rheinmetal.tianshu.mc.mixin;

import com.rheinmetal.tianshu.mc.event.PlayerFacts;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Player.class)
abstract class PlayerEatMixin {
    // At this point the item has chosen to feed the player and the stack still has its components.
    @Inject(method = "eat(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/item/ItemStack;", at = @At("HEAD"))
    private void tianshu$onEat(Level level, ItemStack food, CallbackInfoReturnable<ItemStack> callback) {
        if ((Object) this instanceof ServerPlayer player) {
            PlayerFacts.ate(player, food);
        }
    }
}
