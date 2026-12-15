package com.rheinmetal.tianshu.fabric.mixin;

import com.rheinmetal.tianshu.fabric.ClientConnectionAccess;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** Exposes the connection through a mapped adapter boundary for configuration-time rejection. */
@Mixin(ClientCommonPacketListenerImpl.class)
public abstract class ClientConnectionMixin implements ClientConnectionAccess {

    @Shadow
    @Final
    protected Connection connection;

    @Override
    public Connection tianshu$getConnection() {
        return connection;
    }
}
