package com.rheinmetal.tianshu.fabric;

import net.minecraft.network.Connection;

/** A narrow access point for closing a connection during Fabric configuration. */
public interface ClientConnectionAccess {

    Connection tianshu$getConnection();
}
