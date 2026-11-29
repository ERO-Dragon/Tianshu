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

import static org.junit.jupiter.api.Assertions.*;

class EchoSettingsSaveTest {
    @Test
    void switchingBackendWithDefaultVoiceSavesAndClearsTheConsoleDraft(@TempDir Path dir) {
        Path file = dir.resolve("echo.properties");
        var config = new EchoConfig(new PropertyModuleConfigStore(file, LogSink.NOOP), dir);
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
            var options = (SettingsTemplateModel.OptionGroup) panel.templates().getFirst();
            var mode = (SettingsTemplateModel.SelectEntry<?>) options.entries().getFirst();
            assertEquals("tts.backend.mode", mode.id());
            choose(mode, "cloud");
            assertTrue(coordinator.canSave());
            assertTrue(coordinator.saveAll().success());
            assertFalse(coordinator.canSave());
            assertFalse(coordinator.dirty(category.moduleId()));
            assertEquals("cloud", new EchoConfig(new PropertyModuleConfigStore(file, LogSink.NOOP), dir)
                    .getTtsBackendMode());
            choose(mode, "local");
            coordinator.reset(category.moduleId());
            assertEquals("cloud", mode.getter().get());
            assertFalse(coordinator.dirty());
        }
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
