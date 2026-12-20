package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.entity.EntitySlot;
import net.minecraft.world.entity.EquipmentSlot;

/**
 * The one mapping between the platform's equipment positions and the game's.
 *
 * <p>It lives on its own because writing it twice is how the two halves drift: the registry mirrors items onto a carrier
 * with one spelling, a read asks for a position with another, and the failure is a worn item nobody can see. Spelled
 * once, a new position is added in one place.</p>
 */
public final class McSlots {

    private McSlots() {
    }

    public static EquipmentSlot of(EntitySlot slot) {
        return switch (slot) {
            case MAIN_HAND -> EquipmentSlot.MAINHAND;
            case OFF_HAND -> EquipmentSlot.OFFHAND;
            case HEAD -> EquipmentSlot.HEAD;
            case CHEST -> EquipmentSlot.CHEST;
            case LEGS -> EquipmentSlot.LEGS;
            case FEET -> EquipmentSlot.FEET;
        };
    }
}
