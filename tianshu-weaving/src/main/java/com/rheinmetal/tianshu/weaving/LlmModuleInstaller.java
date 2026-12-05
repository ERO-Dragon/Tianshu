package com.rheinmetal.tianshu.weaving;

import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.weaving.settings.WeavingConfiguration;
import com.rheinmetal.tianshu.core.lifecycle.TianshuModuleHost;
import com.rheinmetal.tianshu.core.lifecycle.module.ModuleServiceRegistry;
import com.rheinmetal.tianshu.core.lifecycle.module.TianshuModuleInstaller;
import com.rheinmetal.tianshu.model.NativeModelLoadQueue;
import com.rheinmetal.tianshu.protocol.runtime.ModuleRuntimeAccess;

import java.util.function.Supplier;

public final class LlmModuleInstaller implements TianshuModuleInstaller {
    private final Supplier<LlmModule> moduleFactory;

    public LlmModuleInstaller(IGameEnvironment env, WeavingConfiguration config, ModuleRuntimeAccess moduleRuntime) {
        this(env, config, moduleRuntime, null);
    }

    public LlmModuleInstaller(IGameEnvironment env, WeavingConfiguration config, ModuleRuntimeAccess moduleRuntime,
                              NativeModelLoadQueue loadQueue) {
        this(() -> new LlmModule(env, config, moduleRuntime, loadQueue));
    }

    LlmModuleInstaller(Supplier<LlmModule> moduleFactory) {
        this.moduleFactory = moduleFactory;
    }

    @Override
    public void install(TianshuModuleHost moduleHost, ModuleServiceRegistry moduleServices) {
        moduleHost.registerOptionalModule(
                moduleFactory.get(),
                LlmRuntimeCapabilities.LLM_SESSION,
                LlmRuntimeCapabilities.LLM_REQUEST_ADVANCED,
                LlmRuntimeCapabilities.LLM_REQUEST,
                LlmRuntimeCapabilities.LLM_CACHE_MANAGE,
                LlmRuntimeCapabilities.LLM_PRIMITIVE_QUERY
        );
    }
}
