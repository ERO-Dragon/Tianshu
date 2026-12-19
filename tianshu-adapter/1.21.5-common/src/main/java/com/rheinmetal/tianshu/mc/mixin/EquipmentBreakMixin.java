package com.rheinmetal.tianshu.mc.mixin;

import com.rheinmetal.tianshu.mc.body.BodyEvents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The same break hook runs for a carrier, its player and its temporary vanilla action context. */
@Mixin(LivingEntity.class)
abstract class EquipmentBreakMixin {
    @Inject(method = "onEquippedItemBroken", at = @At("RETURN"))
    private void tianshu$equipmentBroken(Item item, EquipmentSlot slot, CallbackInfo callback) {
        BodyEvents.equipmentBroken((LivingEntity) (Object) this, item, slot);
    }
}
