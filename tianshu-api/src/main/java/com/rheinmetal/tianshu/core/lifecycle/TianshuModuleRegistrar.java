package com.rheinmetal.tianshu.core.lifecycle;

import com.rheinmetal.tianshu.core.lifecycle.module.TianshuModuleInstaller;

/** Contributes installers and settings pages whose lifetime is the current world session. */
public interface TianshuModuleRegistrar extends TianshuModuleSettingsRegistrar {
    void addModule(TianshuModuleInstaller installer);
}
