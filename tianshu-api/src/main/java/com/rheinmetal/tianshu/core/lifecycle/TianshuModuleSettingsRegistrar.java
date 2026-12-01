package com.rheinmetal.tianshu.core.lifecycle;

import com.rheinmetal.tianshu.client.settings.registry.TianshuSettingsRegistrySource;

/** Collects settings pages for the lifetime of the contribution. */
@FunctionalInterface
public interface TianshuModuleSettingsRegistrar {
    void addSettings(TianshuSettingsRegistrySource source);
}
