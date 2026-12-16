package com.rheinmetal.tianshu.mc.host;

import java.util.UUID;

/** Releases data allocated by the server player list when a login fails before registration. */
public interface PlayerLoginCache {
    void tianshu$discardUnregisteredPlayer(UUID id);
}
