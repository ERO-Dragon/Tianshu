package com.rheinmetal.tianshu.echo.settings;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.api.assembly.ModuleRuntimeServices;
import com.rheinmetal.tianshu.client.api.settings.ModuleSettingsContext;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerModel;
import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.host.ClientScheduler;
import com.rheinmetal.tianshu.client.host.ClientTextProvider;
import com.rheinmetal.tianshu.client.settings.model.ModuleSettingsPanelModel;
import com.rheinmetal.tianshu.client.settings.model.SettingsTemplateModel;
import com.rheinmetal.tianshu.client.settings.registry.TianshuSettingsRegistry;
import com.rheinmetal.tianshu.client.settings.session.SettingsCoordinator;
import com.rheinmetal.tianshu.core.config.PropertyModuleConfigStore;
import com.rheinmetal.tianshu.core.runtime.RuntimeRefreshReason;
import com.rheinmetal.tianshu.client.host.ClientUiHost;
import com.rheinmetal.tianshu.echo.TtsModuleService;
import com.rheinmetal.tianshu.echo.runtime.LoopbackAudioBridge;
import com.rheinmetal.tianshu.echo.runtime.TtsBackendSnapshot;
import com.rheinmetal.tianshu.echo.runtime.TtsRequest;
import com.rheinmetal.tianshu.echo.runtime.TtsRuntime;
import com.rheinmetal.tianshu.echo.synthesis.CloudTtsBackendSelection;
import com.rheinmetal.tianshu.echo.synthesis.LocalTtsBackendSelection;
import com.rheinmetal.tianshu.echo.synthesis.TtsResolvedModel;
import com.rheinmetal.tianshu.echo.synthesis.TtsAudioSink;
import com.rheinmetal.tianshu.echo.synthesis.TtsBackendSelection;
import com.rheinmetal.tianshu.echo.synthesis.TtsSynthesisEngine;
import com.rheinmetal.tianshu.echo.TtsModelService;
import com.rheinmetal.tianshu.echo.TtsVoiceLibraryService;
import com.rheinmetal.tianshu.model.ModelAvailabilitySnapshot;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolExecutorManager;
import com.rheinmetal.tianshu.protocol.status.ModuleStatus;
import com.rheinmetal.tianshu.protocol.status.ModuleStatusQuery;
import com.rheinmetal.tianshu.testkit.FakeGameEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class EchoSettingsSaveTest {
    @Test
    void switchingBackendWithDefaultVoiceSavesAndClearsTheConsoleDraft(@TempDir Path dir) {
        Path file = dir.resolve("echo.properties");
        var store = new PropertyModuleConfigStore(file, LogSink.NOOP);
        String endpoint = "wss://proxy.invalid/tts";
        store.setString("cloudEndpoint", endpoint);
        var config = new EchoConfig(store, EchoStorage.dataDirectory(dir));
        config.setTtsPreviewText("preview");
        var coordinator = new SettingsCoordinator();
        var context = new ModuleSettingsContext() {
            public SettingsCoordinator settingsCoordinator() { return coordinator; }
            public void showStatus(UiText message, long durationMillis) {}
        };
        // Background library refreshes have no screen to redraw in this test.
        var scheduler = new ClientScheduler() {
            public void execute(Runnable repaint) {}
            public boolean isOnMainThread() { return true; }
        };
        var env = new FakeGameEnvironment();
        try (var executors = new ProtocolExecutorManager(Runnable::run)) {
            var services = new Services(Map.of(
                    TtsModelService.class, new TtsModelService(env, config, executors),
                    TtsVoiceLibraryService.class, new TtsVoiceLibraryService(env, config, executors)));
            var registry = new TianshuSettingsRegistry();
            new EchoSettingsRegistrySource(services, config, scheduler, null, null, ClientTextProvider.NOOP)
                    .contribute(registry, context);
            var category = registry.categories().getFirst();
            var panel = new ModuleSettingsPanelModel();
            category.panelFactory().build(panel, context);
            var mode = panel.templates().stream()
                    .filter(SettingsTemplateModel.OptionGroup.class::isInstance)
                    .map(SettingsTemplateModel.OptionGroup.class::cast)
                    .flatMap(group -> group.entries().stream())
                    .filter(SettingsTemplateModel.SelectEntry.class::isInstance)
                    .map(entry -> (SettingsTemplateModel.SelectEntry<?>) entry)
                    .filter(entry -> "tts.backend.mode".equals(entry.id()))
                    .findFirst().orElseThrow();
            choose(mode, "cloud");
            assertTrue(coordinator.canSave());
            assertTrue(coordinator.saveAll().success());
            assertFalse(coordinator.canSave());
            assertFalse(coordinator.dirty(category.moduleId()));
            var saved = new EchoConfig(new PropertyModuleConfigStore(file, LogSink.NOOP),
                    EchoStorage.dataDirectory(dir));
            assertEquals("cloud", saved.getTtsBackendMode());
            assertEquals(endpoint, saved.getCloudEndpoint());
            choose(mode, "local");
            coordinator.reset(category.moduleId());
            assertEquals("cloud", mode.getter().get());
            assertFalse(coordinator.dirty());
        }
    }

    @Test
    void localControlsFollowTheSelectedModelsVoiceCapabilities(@TempDir Path dir) {
        var config = new EchoConfig(new PropertyModuleConfigStore(dir.resolve("echo.properties"), LogSink.NOOP), EchoStorage.dataDirectory(dir));
        config.setCustomTtsName("PocketTTS-ZH-6L-ONNX");
        var env = new FakeGameEnvironment();
        var context = new ModuleSettingsContext() {
            final SettingsCoordinator coordinator = new SettingsCoordinator();
            public SettingsCoordinator settingsCoordinator() { return coordinator; }
            public void showStatus(UiText message, long durationMillis) {}
        };
        var scheduler = new ClientScheduler() {
            public void execute(Runnable repaint) {}
            public boolean isOnMainThread() { return true; }
        };
        try (var executors = new ProtocolExecutorManager(Runnable::run)) {
            var models = new TtsModelService(env, config, executors);
            var registry = new TianshuSettingsRegistry();
            var services = new Services(Map.of(TtsModelService.class, models, TtsModuleService.class, new TtsModuleService(),
                    TtsVoiceLibraryService.class, new TtsVoiceLibraryService(env, config, executors)));
            new EchoSettingsRegistrySource(services, config, scheduler, null, null, ClientTextProvider.NOOP)
                    .contribute(registry, context);
            var panel = new ModuleSettingsPanelModel();
            registry.categories().getFirst().panelFactory().build(panel, context);
            var layout = (SettingsTemplateModel.Columns) panel.templates().getLast();
            var groups = layout.columns().getFirst().stream().map(SettingsTemplateModel.CompoundGroup.class::cast).toList();
            assertEquals(List.of("tts.main", "tts.preview", "tts.voice.actions"), groups.stream().map(SettingsTemplateModel::id).toList());
            var main = groups.get(0);
            assertEquals("tts.download.status", main.statuses().getFirst().id());
            assertEquals("tts.preview.status", groups.get(1).statuses().getFirst().id());
            var voice = groups.get(2);
            assertEquals("tts.voice.selected", voice.statuses().getFirst().id());
            @SuppressWarnings("unchecked")
            var model = (SettingsTemplateModel.SelectEntry<String>) main.options().getFirst();
            assertTrue(voice.visible().getAsBoolean());
            model.setter().accept("PocketTTS-EN-ONNX");
            assertTrue(voice.visible().getAsBoolean());
            assertTrue(voice.actions().stream().anyMatch(action -> action.id().equals("tts.voice.folder")));
            model.setter().accept("vits-melo-tts-zh_en");
            assertFalse(voice.visible().getAsBoolean());
            assertTrue(main.actions().isEmpty());
        }
    }

    @Test
    void aDraftTracksAvailabilityPublishedByAnotherDownloadWithoutItsOwnCallback(@TempDir Path dir) {
        var config = new EchoConfig(new PropertyModuleConfigStore(dir.resolve("echo.properties"), LogSink.NOOP),
                EchoStorage.dataDirectory(dir));
        config.setTtsEnabled(true);
        config.setTtsPreviewText("preview");
        var context = new ModuleSettingsContext() {
            final SettingsCoordinator coordinator = new SettingsCoordinator();
            public SettingsCoordinator settingsCoordinator() { return coordinator; }
            public void showStatus(UiText message, long durationMillis) {}
        };
        var scheduler = new ClientScheduler() {
            public void execute(Runnable repaint) {}
            public boolean isOnMainThread() { return true; }
        };
        var env = new FakeGameEnvironment();
        try (var executors = new ProtocolExecutorManager(Runnable::run)) {
            var models = new TtsModelService(env, config, executors) {
                ModelAvailabilitySnapshot published = ModelAvailabilitySnapshot.empty();
                @Override public ModelAvailabilitySnapshot modelAvailability() { return published; }
            };
            String name = models.catalog().getFirst().name;
            config.setCustomTtsName(name);
            var registry = new TianshuSettingsRegistry();
            var services = new Services(Map.of(TtsModelService.class, models, TtsModuleService.class, new TtsModuleService(),
                    TtsVoiceLibraryService.class, new TtsVoiceLibraryService(env, config, executors)));
            new EchoSettingsRegistrySource(services, config, scheduler, null, null, ClientTextProvider.NOOP)
                    .contribute(registry, context);
            var draft = context.settingsSessions().sessions().getFirst();
            assertTrue(draft.validate().success(), "An unscanned model has unknown availability");
            models.published = new ModelAvailabilitySnapshot(Map.of(name, new ModelAvailabilitySnapshot.Entry(false, 0)), true, 1);
            assertFalse(draft.validate().success());
            models.published = new ModelAvailabilitySnapshot(Map.of(name, new ModelAvailabilitySnapshot.Entry(true, 1)), true, 2);
            assertTrue(draft.validate().success());

            var panel = new ModuleSettingsPanelModel();
            registry.categories().getFirst().panelFactory().build(panel, context);
            var layout = (SettingsTemplateModel.Columns) panel.templates().getLast();
            var main = (SettingsTemplateModel.CompoundGroup) layout.columns().getFirst().getFirst();
            var selected = (SettingsTemplateModel.SelectEntry<?>) main.options().getFirst();
            assertTrue(selected.values().contains(name));
        }
    }

    @Test
    void theDownloadPageCarriesNoFilterOrSortControls(@TempDir Path dir) {
        var config = new EchoConfig(new PropertyModuleConfigStore(dir.resolve("echo.properties"), LogSink.NOOP), EchoStorage.dataDirectory(dir));
        config.setCustomTtsName("PocketTTS-ZH-6L-ONNX");
        var env = new FakeGameEnvironment();
        var context = new ModuleSettingsContext() {
            final SettingsCoordinator coordinator = new SettingsCoordinator();
            public SettingsCoordinator settingsCoordinator() { return coordinator; }
            public void showStatus(UiText message, long durationMillis) {}
        };
        var scheduler = new ClientScheduler() {
            public void execute(Runnable repaint) {}
            public boolean isOnMainThread() { return true; }
        };
        try (var executors = new ProtocolExecutorManager(Runnable::run)) {
            var services = new Services(Map.of(
                    TtsModelService.class, new TtsModelService(env, config, executors),
                    TtsModuleService.class, new TtsModuleService(),
                    TtsVoiceLibraryService.class, new TtsVoiceLibraryService(env, config, executors)));
            var registry = new TianshuSettingsRegistry();
            new EchoSettingsRegistrySource(services, config, scheduler, null, null, ClientTextProvider.NOOP)
                    .contribute(registry, context);
            var panel = new ModuleSettingsPanelModel();
            registry.categories().getFirst().panelFactory().build(panel, context);
            var layout = (SettingsTemplateModel.Columns) panel.templates().getLast();
            var catalog = (SettingsTemplateModel.CatalogGroup<?>) layout.columns().getLast().stream()
                    .filter(SettingsTemplateModel.CatalogGroup.class::isInstance)
                    .findFirst().orElseThrow();
            assertTrue(catalog.controls().isEmpty(), "模型筛选与排序控件应已移除");
            @SuppressWarnings("unchecked")
            List<com.rheinmetal.tianshu.echo.model.TtsModelInfo> models =
                    (List<com.rheinmetal.tianshu.echo.model.TtsModelInfo>) catalog.list().items().get();
            // 推荐分并列时按合成质量、性能、名称依次打破平局：ZONOS3(9/9/9) 领先同为 9 分的两个 PocketTTS。
            assertEquals(List.of("ZONOS3-Mini-ONNX-int4", "PocketTTS-EN-ONNX", "PocketTTS-ZH-6L-ONNX",
                            "MOSS-TTS-Nano-100M-ONNX", "vits-melo-tts-zh_en"),
                    models.stream().map(model -> model.name).toList(),
                    "没有排序控件时列表按推荐优先排好，而不是目录文件顺序");
        }
    }

    @Test
    void cloudPreviewRefreshesBothButtonsAfterEachPlayback(@TempDir Path dir) throws Exception {
        verifyRepeatPreview(dir, true);
    }

    @Test
    void closingTheVoiceLayerAfterItsServiceIsUnregisteredDoesNotThrow(@TempDir Path dir) {
        var config = new EchoConfig(new PropertyModuleConfigStore(dir.resolve("echo.properties"), LogSink.NOOP),
                EchoStorage.dataDirectory(dir));
        config.setTtsEnabled(true);
        config.setTtsPreviewText("preview");
        config.setCustomTtsName("ZONOS3-Mini-ONNX-int4");
        var env = new FakeGameEnvironment();
        var host = new ClientUiHost() {
            public void openSettings() {}
            public void requestSettingsRefresh() {}
            public void showStatus(UiText message, long durationMillis) {}
        };
        var context = new ModuleSettingsContext() {
            final SettingsCoordinator coordinator = new SettingsCoordinator();
            public SettingsCoordinator settingsCoordinator() { return coordinator; }
            public void showStatus(UiText message, long durationMillis) {}
        };
        var scheduler = new ClientScheduler() {
            public void execute(Runnable repaint) { repaint.run(); }
            public boolean isOnMainThread() { return true; }
        };
        try (var executors = new ProtocolExecutorManager(Runnable::run)) {
            var services = new HashMap<Class<?>, Object>();
            services.put(TtsModelService.class, new TtsModelService(env, config, executors));
            services.put(TtsModuleService.class, new TtsModuleService());
            services.put(TtsVoiceLibraryService.class, new TtsVoiceLibraryService(env, config, executors));
            var opened = new AtomicReference<SettingsLayerModel>();
            var registry = new TianshuSettingsRegistry();
            new EchoSettingsRegistrySource(new Services(services), config, scheduler, host, null,
                    ClientTextProvider.NOOP, opened::set).contribute(registry, context);

            var panel = new ModuleSettingsPanelModel();
            registry.categories().getFirst().panelFactory().build(panel, context);
            var layout = (SettingsTemplateModel.Columns) panel.templates().getLast();
            var openPanel = layout.columns().stream().flatMap(List::stream)
                    .filter(SettingsTemplateModel.CompoundGroup.class::isInstance)
                    .map(SettingsTemplateModel.CompoundGroup.class::cast)
                    .flatMap(group -> group.actions().stream())
                    .filter(entry -> "tts.voice.panel".equals(entry.id()))
                    .findFirst().orElseThrow();
            assertTrue(openPanel.enabled().getAsBoolean());
            openPanel.action().run();
            assertNotNull(opened.get());

            services.remove(TtsVoiceLibraryService.class);
            assertDoesNotThrow(() -> opened.get().onClosed().run());
        }
    }

    @Test
    void localPreviewRefreshesBothButtonsAfterEachPlayback(@TempDir Path dir) throws Exception {
        verifyRepeatPreview(dir, false);
    }

    private void verifyRepeatPreview(Path dir, boolean cloud) throws Exception {
        var config = new EchoConfig(new PropertyModuleConfigStore(dir.resolve("echo.properties"), LogSink.NOOP), EchoStorage.dataDirectory(dir));
        config.setTtsBackendMode(cloud ? "cloud" : "local");
        config.setCustomTtsName("vits-melo-tts-zh_en");
        config.setTtsPreviewText("preview");
        var env = new FakeGameEnvironment();
        var clientTasks = new LinkedBlockingQueue<Runnable>();
        var scheduler = new ClientScheduler() {
            public void execute(Runnable task) { clientTasks.add(task); }
            public boolean isOnMainThread() { return Thread.currentThread() == clientThread; }
            private final Thread clientThread = Thread.currentThread();
        };
        var host = new ClientUiHost() {
            int refreshes;
            public void openSettings() {}
            public void requestSettingsRefresh() { refreshes++; }
            public void showStatus(UiText message, long durationMillis) {}
        };
        var context = new ModuleSettingsContext() {
            final SettingsCoordinator coordinator = new SettingsCoordinator();
            public SettingsCoordinator settingsCoordinator() { return coordinator; }
            public void showStatus(UiText message, long durationMillis) { fail(message.value()); }
        };
        try (var executors = new ProtocolExecutorManager(Runnable::run)) {
            var models = new TtsModelService(env, config, executors);
            if (!cloud) {
                var model = models.findModelByName(config.getCustomTtsName());
                var modelDir = models.resolveModelDir(model);
                Files.createDirectories(modelDir);
                Files.createFile(modelDir.resolve(model.modelFiles.getFirst()));
                Files.createFile(modelDir.resolve("tokens.txt"));
                for (String file : model.lexiconFiles) Files.createFile(modelDir.resolve(file));
                for (String file : model.ruleFsts) Files.createFile(modelDir.resolve(file));
                var scanned = new CompletableFuture<Void>();
                models.refreshModelAvailabilityAsync(() -> scanned.complete(null));
                scanned.get(5, TimeUnit.SECONDS);
            }
            var engine = new PreviewEngine(models);
            TtsBackendSelection original = cloud
                    ? engine.selectionFor(config.getCustomTtsName()).orElseThrow()
                    : new CloudTtsBackendSelection(new com.rheinmetal.tianshu.echo.synthesis.cloud.TtsCloudSettings("", "", "").toProfile());
            engine.useSelection(original);
            var runtime = new TtsRuntime(env, executors, engine, new LoopbackAudioBridge(), null, null);
            try {
                var ready = new CompletableFuture<Boolean>();
                assertTrue(runtime.prepare(ready::complete).accepted());
                assertTrue(ready.get(5, TimeUnit.SECONDS));
                var module = new TtsModuleService();
                module.bindRuntime(runtime);
                module.bindModelService(models);
                var services = new Services(Map.of(
                        TtsModuleService.class, module,
                        TtsModelService.class, models,
                        TtsVoiceLibraryService.class, new TtsVoiceLibraryService(env, config, executors)));
                var registry = new TianshuSettingsRegistry();
                new EchoSettingsRegistrySource(services, config, scheduler, host, null, ClientTextProvider.NOOP)
                        .contribute(registry, context);
                var panel = new ModuleSettingsPanelModel();
                registry.categories().getFirst().panelFactory().build(panel, context);
                var column = panel.templates().stream().filter(SettingsTemplateModel.Columns.class::isInstance)
                        .map(SettingsTemplateModel.Columns.class::cast).findFirst().orElseThrow().columns().getFirst();
                if (cloud) {
                    var options = column.stream().filter(SettingsTemplateModel.OptionGroup.class::isInstance)
                            .map(SettingsTemplateModel.OptionGroup.class::cast).findFirst().orElseThrow().entries();
                    assertFalse(options.stream().anyMatch(option -> option.id().equals("tts.cloud.endpoint")));
                    var rows = column.stream().filter(SettingsTemplateModel.StatusGroup.class::isInstance)
                            .map(SettingsTemplateModel.StatusGroup.class::cast).findFirst().orElseThrow().entries();
                    assertFalse(rows.stream().anyMatch(row -> row.id().equals("tts.cloud.endpoint")));
                }
                var preview = column.stream().filter(SettingsTemplateModel.CompoundGroup.class::isInstance)
                        .map(SettingsTemplateModel.CompoundGroup.class::cast).filter(group -> group.id().equals("tts.preview"))
                        .findFirst().orElseThrow();
                var status = preview.statuses().stream().filter(row -> row.id().equals("tts.preview.status")).findFirst().orElseThrow();
                var buttons = preview.actions();
                var start = buttons.stream().filter(b -> b.id().equals("tts.preview.start")).findFirst().orElseThrow();
                var stop = buttons.stream().filter(b -> b.id().equals("tts.preview.stop")).findFirst().orElseThrow();
                for (int play = 0; play < 2; play++) {
                    assertTrue(start.enabled().getAsBoolean());
                    assertFalse(stop.enabled().getAsBoolean());
                    start.action().run();
                    assertFalse(start.enabled().getAsBoolean());
                    assertTrue(stop.enabled().getAsBoolean());
                    while (stop.enabled().getAsBoolean()) {
                        var task = clientTasks.poll(5, TimeUnit.SECONDS);
                        assertNotNull(task, "Playback did not deliver a terminal callback to the settings page");
                        int before = host.refreshes;
                        task.run();
                        if (!stop.enabled().getAsBoolean()) {
                            assertTrue(host.refreshes > before, "Completion must request a widget rebuild");
                        }
                    }
                    assertTrue(start.enabled().getAsBoolean());
                    assertEquals(Optional.of(original), engine.activeSelection());
                    assertEquals("tianshu.gui.tts.status.preview_complete", status.value().get().value());
                }
                // The settings box is the whole input: nothing from the model catalog, the model name or a
                // default sentence may join it, so a wrong-sounding preview can only come from the text that
                // was actually typed (or from the voice the model was given).
                assertEquals(List.of("preview", "preview"), List.copyOf(engine.spokenTexts),
                        "the preview must speak exactly what the text box holds");
            } finally {
                runtime.stop();
            }
        }
    }

    private static final class PreviewEngine implements TtsSynthesisEngine {
        private final TtsModelService models;
        /** Every text this engine was asked to speak, in order: the preview must hand over the box text alone. */
        private final List<String> spokenTexts = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        private volatile TtsBackendSelection active;

        PreviewEngine(TtsModelService models) {
            this.models = models;
        }

        public Optional<TtsBackendSelection> activeSelection() { return Optional.ofNullable(active); }
        public boolean initialize() { return true; }
        public boolean isInitialized() { return true; }
        public boolean isAutoregressive() { return false; }
        public int sampleRate() { return 24000; }
        public TtsBackendSnapshot backendSnapshot() { return TtsBackendSnapshot.unavailable(); }
        public boolean useModel(String modelName) { return false; }
        public Optional<TtsBackendSelection> selectionFor(String name) {
            return Optional.ofNullable(models.findModelByName(name))
                    .map(info -> new LocalTtsBackendSelection(new TtsResolvedModel(models.resolveModelDir(info), info, null)));
        }
        public boolean useSelection(TtsBackendSelection selection) {
            active = selection;
            return true;
        }
        public void synthesize(TtsRequest request, TtsAudioSink sink) {
            spokenTexts.add(request.text());
            sink.accept(new byte[sampleRate() * Short.BYTES * 2]);
        }
        public void interrupt() {}
        public void shutdown() {}
    }

    private static <T> void choose(SettingsTemplateModel.SelectEntry<T> entry, String id) {
        entry.setter().accept(entry.values().stream().filter(id::equals).findFirst().orElseThrow());
    }

    private record Services(Map<Class<?>, Object> entries) implements ModuleRuntimeServices {
        public <T> Optional<T> findService(Class<T> type) {
            return Optional.ofNullable(type.cast(entries.get(type)));
        }
        public <T> T requireService(Class<T> type) { return findService(type).orElseThrow(); }
        public void requestRefresh(RuntimeRefreshReason reason) {}
        public List<ModuleStatus> queryModuleStatuses(ModuleStatusQuery query) { return List.of(); }
    }
}
