package com.rheinmetal.tianshu.echo.settings;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.api.assembly.ModuleRuntimeServices;
import com.rheinmetal.tianshu.client.api.settings.ModuleSettingsContext;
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
import com.rheinmetal.tianshu.echo.synthesis.TtsAudioSink;
import com.rheinmetal.tianshu.echo.synthesis.TtsBackendSelection;
import com.rheinmetal.tianshu.echo.synthesis.TtsSynthesisEngine;
import com.rheinmetal.tianshu.echo.TtsModelService;
import com.rheinmetal.tianshu.echo.TtsVoiceLibraryService;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolExecutorManager;
import com.rheinmetal.tianshu.protocol.status.ModuleStatus;
import com.rheinmetal.tianshu.protocol.status.ModuleStatusQuery;
import com.rheinmetal.tianshu.testkit.FakeGameEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class EchoSettingsSaveTest {
    @Test
    void switchingBackendWithDefaultVoiceSavesAndClearsTheConsoleDraft(@TempDir Path dir) {
        Path file = dir.resolve("echo.properties");
        var store = new PropertyModuleConfigStore(file, LogSink.NOOP);
        String endpoint = "wss://proxy.invalid/tts";
        store.setString("cloudEndpoint", endpoint);
        var config = new EchoConfig(store, dir);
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
            var saved = new EchoConfig(new PropertyModuleConfigStore(file, LogSink.NOOP), dir);
            assertEquals("cloud", saved.getTtsBackendMode());
            assertEquals(endpoint, saved.getCloudEndpoint());
            choose(mode, "local");
            coordinator.reset(category.moduleId());
            assertEquals("cloud", mode.getter().get());
            assertFalse(coordinator.dirty());
        }
    }

    @Test
    void cloudPreviewRefreshesBothButtonsAfterEachPlayback(@TempDir Path dir) throws Exception {
        var config = new EchoConfig(new PropertyModuleConfigStore(dir.resolve("echo.properties"), LogSink.NOOP), dir);
        config.setTtsBackendMode("cloud");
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
            var runtime = new TtsRuntime(env, executors, new PreviewEngine(), new LoopbackAudioBridge(), null, null);
            try {
                var ready = new CompletableFuture<Boolean>();
                assertTrue(runtime.prepare(ready::complete).accepted());
                assertTrue(ready.get(5, TimeUnit.SECONDS));
                var module = new TtsModuleService();
                module.bindRuntime(runtime);
                var services = new Services(Map.of(
                        TtsModuleService.class, module,
                        TtsModelService.class, new TtsModelService(env, config, executors),
                        TtsVoiceLibraryService.class, new TtsVoiceLibraryService(env, config, executors)));
                var registry = new TianshuSettingsRegistry();
                new EchoSettingsRegistrySource(services, config, scheduler, host, null, ClientTextProvider.NOOP)
                        .contribute(registry, context);
                var panel = new ModuleSettingsPanelModel();
                registry.categories().getFirst().panelFactory().build(panel, context);
                var column = panel.templates().stream().filter(SettingsTemplateModel.Columns.class::isInstance)
                        .map(SettingsTemplateModel.Columns.class::cast).findFirst().orElseThrow().columns().getFirst();
                var options = column.stream().filter(SettingsTemplateModel.OptionGroup.class::isInstance)
                        .map(SettingsTemplateModel.OptionGroup.class::cast).findFirst().orElseThrow().entries();
                assertFalse(options.stream().anyMatch(option -> option.id().equals("tts.cloud.endpoint")));
                var rows = column.stream().filter(SettingsTemplateModel.StatusGroup.class::isInstance)
                        .map(SettingsTemplateModel.StatusGroup.class::cast).findFirst().orElseThrow().entries();
                assertFalse(rows.stream().anyMatch(row -> row.id().equals("tts.cloud.endpoint")));
                var status = rows.stream().filter(row -> row.id().equals("tts.preview.status")).findFirst().orElseThrow();
                var buttons = column.stream().filter(SettingsTemplateModel.ActionGroup.class::isInstance)
                        .map(SettingsTemplateModel.ActionGroup.class::cast).findFirst().orElseThrow().entries();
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
                    assertEquals("tianshu.gui.tts.status.preview_complete", status.value().get().value());
                }
            } finally {
                runtime.stop();
            }
        }
    }

    private static final class PreviewEngine implements TtsSynthesisEngine {
        public boolean initialize() { return true; }
        public boolean isInitialized() { return true; }
        public boolean isAutoregressive() { return false; }
        public int sampleRate() { return 24000; }
        public TtsBackendSnapshot backendSnapshot() { return TtsBackendSnapshot.unavailable(); }
        public boolean useModel(String modelName) { return false; }
        public boolean useSelection(TtsBackendSelection selection) { return selection instanceof CloudTtsBackendSelection; }
        public void synthesize(TtsRequest request, TtsAudioSink sink) { sink.accept(new byte[]{1, 2}); }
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
