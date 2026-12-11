package com.rheinmetal.tianshu.weaving;

import com.rheinmetal.tianshu.api.assembly.ClientPorts;
import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.host.DiagnosticChatNotice;
import com.rheinmetal.tianshu.core.lifecycle.TianshuModuleAssemblyContext;
import com.rheinmetal.tianshu.core.lifecycle.TianshuModuleProvider;
import com.rheinmetal.tianshu.core.lifecycle.TianshuModuleRegistrar;
import com.rheinmetal.tianshu.core.lifecycle.TianshuModuleSettingsRegistrar;
import com.rheinmetal.tianshu.weaving.settings.WeavingConfig;
import com.rheinmetal.tianshu.weaving.settings.WeavingSettingsRegistrySource;

import java.nio.file.Path;
import java.util.List;

/**
 * Weaving announces itself to the kernel.
 *
 * <p>Registered from the mod entrypoint, so the kernel never names this module: config, installer and
 * settings page are all built here from the ports the kernel offers. Remove this jar and nothing in the
 * kernel changes.</p>
 */
public final class WeavingModuleProvider implements TianshuModuleProvider {

    private final TianshuModuleAssemblyContext context;

    public WeavingModuleProvider(TianshuModuleAssemblyContext context) {
        this.context = context;
    }

    @Override
    public void contribute(TianshuModuleRegistrar registrar) {
        if (context == null || !context.hasClientPorts()) {
            return;
        }
        ClientPorts ports = context.clientPorts();
        // The wording of this module's progress lines belongs here; the host only looks the codes up.
        ports.diagnosticChat().register("CHAT_COMPLETED", new DiagnosticChatNotice(
                "tianshu.chat.progress.llm.reply", List.of(List.of("input"), List.of("output"))));
        ports.diagnosticChat().register("STREAM_COMPLETED", new DiagnosticChatNotice(
                "tianshu.chat.progress.llm.reply", List.of(List.of("input"), List.of("output"))));
        WeavingConfig config = config(ports);

        registrar.addModule(new LlmModuleInstaller(() -> new LlmModule(
                context.env(),
                config,
                context.moduleRuntime(),
                ports.modelLoadQueue(),
                rejection -> ports.scheduler().execute(() -> ports.presentation().chat(UiText.key(
                        "tianshu.gui.llm.reasoning.rejected", rejection.model(), rejection.tier()))))));
    }

    @Override
    public void contributeSettings(TianshuModuleSettingsRegistrar registrar) {
        if (context == null || !context.hasClientPorts()) {
            return;
        }
        ClientPorts ports = context.clientPorts();
        WeavingConfig config = config(ports);
        registrar.addSettings(new WeavingSettingsRegistrySource(
                context.services(),
                config,
                ports.scheduler(),
                ports.uiHost(),
                ports.settingsLayers()));
    }

    private static WeavingConfig config(ClientPorts ports) {
        Path moduleDirectory = ports.configStores().moduleDirectory();
        // The module id stays namespaced (module.weaving) while the file in the game directory is the
        // plain "weaving.properties" the player expects.
        return new WeavingConfig(
                ports.configStores().forModule(LlmProtocolAdapter.MODULE_ID, "weaving"),
                moduleDirectory,
                ports.texts()::currentLanguage);
    }
}
