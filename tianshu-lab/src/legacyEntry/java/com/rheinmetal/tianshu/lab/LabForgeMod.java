package com.rheinmetal.tianshu.lab;

import com.rheinmetal.tianshu.lab.tool.LabTools;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.network.NetworkRegistry;

/** Forge 47 compares required channels on both peers during login. */
@Mod(LabModuleRegistration.MOD_ID)
public final class LabForgeMod {
    private static final String PROTOCOL = "1";

    public LabForgeMod(FMLJavaModLoadingContext context) {
        NetworkRegistry.newSimpleChannel(new ResourceLocation(LabModuleRegistration.MOD_ID, "hello"),
                () -> PROTOCOL, PROTOCOL::equals, PROTOCOL::equals);
        LabTools.register();
        context.getModEventBus().addListener((FMLClientSetupEvent event) -> LabModuleRegistration.announce());
    }
}
