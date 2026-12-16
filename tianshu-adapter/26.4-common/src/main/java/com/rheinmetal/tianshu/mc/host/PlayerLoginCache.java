package com.rheinmetal.tianshu.mc.host;

import java.util.UUID;

/** Releases stats and listeners for synthetic players that never went through a full login and logout. */
public interface PlayerLoginCache {
    void tianshu$discardUnregisteredPlayer(UUID id);
}
