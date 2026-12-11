package com.rheinmetal.tianshu.intake;

import com.rheinmetal.tianshu.intake.AsrProtocolAdapter;

import com.rheinmetal.tianshu.ia.IaProtocolAdapter;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.api.assembly.ClientPorts;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.game.NamedObjectDictionary;
import com.rheinmetal.tianshu.api.game.NamedObjectIndex;
import com.rheinmetal.tianshu.core.lifecycle.TianshuModuleAssemblyContext;
import com.rheinmetal.tianshu.core.lifecycle.TianshuModuleProvider;
import com.rheinmetal.tianshu.core.lifecycle.TianshuModuleRegistrar;
import com.rheinmetal.tianshu.core.lifecycle.TianshuModuleSettingsRegistrar;
import com.rheinmetal.tianshu.intake.index.ClientIrNamedObjectEnhancer;
import com.rheinmetal.tianshu.intake.index.ClientNamedObjectIndexManager;
import com.rheinmetal.tianshu.ia.settings.IaDefaultOwnerConfig;
import com.rheinmetal.tianshu.intake.settings.IntakeConfig;
import com.rheinmetal.tianshu.intake.settings.IntakeSettingsRegistrySource;
import com.rheinmetal.tianshu.client.host.DiagnosticChatNotice;

import java.nio.file.Path;

/**
 * Intake announces itself to the kernel.
 *
 * <p>It also owns the named-object index: the platform only supplies the dictionary snapshot, and this
 * module decides where the index caches, when it is built and when it is released. The kernel can observe
 * it through {@link NamedObjectIndex} but never drives it, so removing this jar removes the index too.</p>
 */
public final class IntakeModuleProvider implements TianshuModuleProvider {

    private static final String INDEX_REASON = "intake.assembly";

    private final TianshuModuleAssemblyContext context;

    public IntakeModuleProvider(TianshuModuleAssemblyContext context) {
        this.context = context;
    }

    @Override
    public void contribute(TianshuModuleRegistrar registrar) {
        if (context == null || !context.hasClientPorts()) {
            return;
        }
        ClientPorts ports = context.clientPorts();
        // The wording of this module's progress lines belongs here; the host only looks the codes up.
        ports.diagnosticChat().register("RECOGNITION_COMPLETE",
                DiagnosticChatNotice.single("tianshu.chat.progress.asr.recognition", "text", "output", "input"));
        ports.diagnosticChat().register("STREAM_RESULT",
                DiagnosticChatNotice.single("tianshu.chat.progress.asr.recognition", "text", "output", "input"));
        // The repair lane's own lines: the sentence it produced, and the evidence it matched. Both are only
        // ever spoken when the debug switch is on; the catalogue just supplies the module's vocabulary.
        ports.diagnosticChat().register("ANALYSIS_PUBLISHED",
                new DiagnosticChatNotice("tianshu.chat.progress.ir.analysis", java.util.List.of(
                        java.util.List.of("rawText"),
                        java.util.List.of("repairedText"),
                        java.util.List.of("normalizedText"))));
        ports.diagnosticChat().register("IR_MATCHES",
                new DiagnosticChatNotice("tianshu.chat.progress.ir.matches", java.util.List.of(
                        java.util.List.of("objectMatches"),
                        java.util.List.of("moduleMatches"))));
        Path moduleDirectory = ports.configStores().moduleDirectory();
        Path dataDirectory = IntakeDataDirectory.resolve(moduleDirectory, context.env().logs());
        IntakeConfig config = config(ports, dataDirectory);

        String selectedMic = config.getSelectedMicName();
        if (selectedMic != null && !selectedMic.isBlank() && ports.audioDevices() != null) {
            ports.audioDevices().selectMic(selectedMic);
        }

        registrar.addModule(new AsrModuleInstaller(
                context.audioBridge(),
                context.moduleRuntime(),
                context.env(),
                config,
                context.voiceInputGate(),
                context.interruptionSignal(),
                ports.modelLoadQueue(),
                new ClientIrNamedObjectEnhancer(index(ports, dataDirectory, context.env().logs()))));
    }

    @Override
    public void contributeSettings(TianshuModuleSettingsRegistrar registrar) {
        if (context == null || !context.hasClientPorts()) {
            return;
        }
        ClientPorts ports = context.clientPorts();
        IntakeConfig config = config(ports,
                IntakeDataDirectory.resolve(ports.configStores().moduleDirectory(), context.env().logs()));
        registrar.addSettings(new IntakeSettingsRegistrySource(
                context.services(),
                config,
                context.audioBridge(),
                ports.scheduler(),
                ports.uiHost(),
                ports.texts(),
                ports.audioDevices(),
                new IaDefaultOwnerConfig(ports.configStores().forModule(IaProtocolAdapter.MODULE_ID)),
                ports.debugEnabled()));
    }

    /**
     * One index per process, built lazily on first assembly.
     *
     * <p>It is registered under {@link NamedObjectIndex} so the kernel can drive nothing and observe
     * everything: a diagnostics view can ask it to reload, and an absent intake jar simply leaves the port
     * unregistered.</p>
     */
    private static ClientNamedObjectIndexManager index(ClientPorts ports, Path dataDirectory, LogSink logs) {
        synchronized (IntakeModuleProvider.class) {
            return TianshuRuntimePorts.find(ClientNamedObjectIndexManager.class).orElseGet(() -> {
                NamedObjectDictionary dictionary = TianshuRuntimePorts.find(NamedObjectDictionary.class)
                        .orElse(null);
                ClientNamedObjectIndexManager created = new ClientNamedObjectIndexManager(
                        dictionary,
                        dataDirectory.resolve("index"),
                        ports.texts()::currentLanguage,
                        logs);
                created.initializeAsync(INDEX_REASON);
                TianshuRuntimePorts.register(NamedObjectIndex.class, created);
                TianshuRuntimePorts.register(ClientNamedObjectIndexManager.class, created);
                return created;
            });
        }
    }

    private static IntakeConfig config(ClientPorts ports, Path dataDirectory) {
        return new IntakeConfig(
                ports.configStores().forModule(AsrProtocolAdapter.MODULE_ID),
                dataDirectory,
                ports.texts()::currentLanguage);
    }
}
