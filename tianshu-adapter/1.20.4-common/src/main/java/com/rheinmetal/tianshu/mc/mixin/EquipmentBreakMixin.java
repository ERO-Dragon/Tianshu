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
 * The same break hook runs for a carrier, its player and its temporary vanilla action context.
 *
 * <p>1.20.4 has no {@code onEquippedItemBroken}: that method arrived with the 1.20.5 data-component rewrite, which made a
 * broken stack a component change rather than a stack loss. On this era every break reports itself through
 * {@link LivingEntity#broadcastBreakEvent(EquipmentSlot)} instead, so that is the hook. The stack is still in its slot
 * when the call is made — {@code ItemStack#hurtAndBreak} shrinks it only after the callback returns — so the item is
 * read back from the slot rather than passed in. The {@code InteractionHand} overload delegates to this one, so a melee
 * swing is reported once, not twice.</p>
 */
@Mixin(LivingEntity.class)
abstract class EquipmentBreakMixin {
    @Inject(method = "broadcastBreakEvent(Lnet/minecraft/world/entity/EquipmentSlot;)V", at = @At("HEAD"))
    private void tianshu$equipmentBroken(EquipmentSlot slot, CallbackInfo callback) {
        LivingEntity self = (LivingEntity) (Object) this;
        ItemStack broken = self.getItemBySlot(slot);
        if (!broken.isEmpty()) {
            BodyEvents.equipmentBroken(self, broken.getItem(), slot);
        }
    }
}
