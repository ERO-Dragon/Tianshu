package com.rheinmetal.tianshu.intake;

import com.rheinmetal.tianshu.ia.IaProtocolAdapter;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.api.assembly.ClientPorts;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.game.NamedObjectDictionary;
import com.rheinmetal.tianshu.api.game.NamedObjectIndex;
import com.rheinmetal.tianshu.api.config.ModuleConfigStore;
import com.rheinmetal.tianshu.core.config.PropertyModuleConfigStore;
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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Intake announces itself to the kernel.
 *
 * <p>It also owns the named-object index: the platform only supplies the dictionary snapshot, and this
 * module decides where the index caches, when it is built and when it is released. The kernel can observe
 * it through {@link NamedObjectIndex} but never drives it, so removing this jar removes the index too.</p>
 */
public final class IntakeModuleProvider implements TianshuModuleProvider {

    private static final String INDEX_REASON = "intake.assembly";
    /**
     * The file this module's settings live in. The module id stays protocol identity; the kernel names
     * the file after this storage name, so it is {@code intake.properties} instead of the id-derived name.
     */
    private static final String SETTINGS_STORAGE_NAME = "intake";
    private static final String SETTINGS_FILE = SETTINGS_STORAGE_NAME + ".properties";
    /**
     * The names the settings file has had. {@code module.asr} is the id this module carried before the
     * rename, {@code module.intake} a build in between; both must hand their keys over rather than
     * looking like a fresh install.
     */
    private static final List<String> LEGACY_SETTINGS_FILES = List.of(
            "module.asr.properties", "module.intake.properties");

    private final TianshuModuleAssemblyContext context;

    public IntakeModuleProvider(TianshuModuleAssemblyContext context) {
        this.context = context;
    }

    /**
     * Moves a settings file written under an older name into place. The keys inside are unchanged, so
     * the player keeps the microphone, model choice and enable switch they already set.
     */
    static void migrateLegacyConfiguration(Path moduleDirectory, LogSink logs) {
        Path current = moduleDirectory.resolve(SETTINGS_FILE);
        if (Files.exists(current)) {
            return;
        }
        for (String legacyName : LEGACY_SETTINGS_FILES) {
            Path legacy = moduleDirectory.resolve(legacyName);
            if (!Files.exists(legacy)) {
                continue;
            }
            try {
                Files.move(legacy, current);
                logs.info("intake settings moved: " + legacy.getFileName() + " -> " + current.getFileName());
            } catch (IOException failure) {
                logs.warn("intake settings could not be renamed, keeping " + legacy.getFileName(), failure);
            }
            return;
        }
    }

    

    @Override
    public void contribute(TianshuModuleRegistrar registrar) {
        if (context == null || !context.hasClientPorts()) {
            return;
        }
        ClientPorts ports = context.clientPorts();
        migrateLegacyConfiguration(ports.configStores().moduleDirectory(), context.env().logs());
        // The wording of this module's progress lines belongs here; the host only looks the codes up.
        ports.diagnosticChat().register("RECOGNITION_COMPLETE",
                DiagnosticChatNotice.single("tianshu.chat.progress.intake.recognition", "text", "output", "input"));
        ports.diagnosticChat().register("STREAM_RESULT",
                DiagnosticChatNotice.single("tianshu.chat.progress.intake.recognition", "text", "output", "input"));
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
        IntakeConfig config = config(ports, dataDirectory, context.env().logs());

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
        migrateLegacyConfiguration(ports.configStores().moduleDirectory(), context.env().logs());
        IntakeConfig config = config(ports,
                IntakeDataDirectory.resolve(ports.configStores().moduleDirectory(), context.env().logs()),
                context.env().logs());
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

    private static IntakeConfig config(ClientPorts ports, Path dataDirectory, LogSink logs) {
        return new IntakeConfig(
                ports.configStores().forModule(AsrProtocolAdapter.MODULE_ID, SETTINGS_STORAGE_NAME),
                dataDirectory,
                ports.texts()::currentLanguage);
    }
}
