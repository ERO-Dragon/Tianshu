package com.rheinmetal.tianshu.mc.host;

import java.util.UUID;

/** Releases data allocated by the ServerPlayer constructor if login fails before registration. */
public interface PlayerLoginCache {
    void tianshu$discardUnregisteredPlayer(UUID id);
}
