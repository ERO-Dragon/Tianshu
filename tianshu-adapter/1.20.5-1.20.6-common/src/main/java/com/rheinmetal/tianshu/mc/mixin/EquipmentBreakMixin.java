package com.rheinmetal.tianshu.mc.mixin;

import com.rheinmetal.tianshu.mc.body.BodyEvents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Reports a broken piece of equipment.
 *
 * <p>Later versions announce this from {@code LivingEntity.onEquippedItemBroken}, which 1.20.6 does not have. Here the
 * only moment that means "this position's item broke" is {@code broadcastBreakEvent} — the game calls it from the break
 * callback of {@code ItemStack.hurtAndBreak}, and again when a mob's equipment is knocked off. Watching it gives the
 * position directly; the item is read from the position itself, which still holds the broken stack because the game
 * shrinks it one line later.</p>
 */
@Mixin(LivingEntity.class)
abstract class EquipmentBreakMixin {

    @Inject(method = "broadcastBreakEvent", at = @At("HEAD"))
    private void tianshu$equipmentBroken(EquipmentSlot slot, CallbackInfo callback) {
        LivingEntity self = (LivingEntity) (Object) this;
        ItemStack broken = self.getItemBySlot(slot);
        if (broken.isEmpty()) {
            return;
        }
        BodyEvents.equipmentBroken(self, broken.getItem(), slot);
    }
}
