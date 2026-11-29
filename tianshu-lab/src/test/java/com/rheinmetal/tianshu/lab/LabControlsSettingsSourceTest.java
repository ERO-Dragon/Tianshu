package com.rheinmetal.tianshu.lab;

import com.rheinmetal.tianshu.client.api.settings.ModuleSettingsContext;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElement;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerModel;
import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.settings.model.ModuleSettingsPanelModel;
import com.rheinmetal.tianshu.client.settings.model.SettingsTemplateModel;
import com.rheinmetal.tianshu.client.settings.registry.TianshuSettingsRegistry;
import com.rheinmetal.tianshu.client.settings.session.SettingsCoordinator;
import com.rheinmetal.tianshu.core.config.PropertyModuleConfigStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class LabControlsSettingsSourceTest {
    @TempDir Path directory;
    private final SettingsCoordinator coordinator = new SettingsCoordinator();
    private final AtomicReference<SettingsLayerModel> layer = new AtomicReference<>();

    @Test
    void dismissDiscardsModalEditsAndApplyRequiresASeparateSave() {
        PropertyModuleConfigStore store = new PropertyModuleConfigStore(directory.resolve("lab.properties"), null);
        ModuleSettingsPanelModel panel = openPage(store);
        var toolbar = template(panel, SettingsTemplateModel.ActionGroup.class);
        Runnable open = toolbar.entries().stream().filter(entry -> entry.id().equals("open")).findFirst().orElseThrow().action();

        open.run();
        var list = layer.get().element("samples", SettingsLayerElement.List.class);
        assertEquals(32, list.visibleItems().size());
        list.search().setTerm().accept("s32");
        assertEquals(List.of("S32"), list.visibleItems());
        list.onSelect().accept("S32");
        list.search().setTerm().accept("x");
        assertTrue(list.visibleItems().isEmpty());
        layer.get().element("name", SettingsLayerElement.Text.class).setter().accept("discard");
        layer.get().onClosed().run();
        assertFalse(coordinator.dirty());

        open.run();
        var name = layer.get().element("name", SettingsLayerElement.Text.class);
        assertEquals("S01", name.currentValue());
        assertEquals("S01", layer.get().element("samples", SettingsLayerElement.List.class).currentSelection());
        var apply = layer.get().element("buttons", SettingsLayerElement.Actions.class).actions().stream()
                .filter(action -> action.id().equals("apply")).findFirst().orElseThrow();
        name.setter().accept(" ");
        assertFalse(apply.isEnabled());
        name.setter().accept("changed");
        assertTrue(apply.isEnabled());
        apply.run().run();
        layer.get().onClosed().run();
        assertTrue(coordinator.dirty(LabControlsSettingsSource.CATEGORY));
        assertEquals("", store.getString("controls.name", ""));
        assertTrue(coordinator.saveAll().success());
        assertFalse(coordinator.dirty());
        assertEquals("changed", new PropertyModuleConfigStore(store.file(), null).getString("controls.name", ""));
    }

    @Test
    void blankPageNameKeepsDraftDirtyUntilReset() {
        var store = new PropertyModuleConfigStore(directory.resolve("lab.properties"), null);
        var columns = template(openPage(store), SettingsTemplateModel.Columns.class);
        var options = (SettingsTemplateModel.OptionGroup) columns.columns().getFirst().getFirst();
        var name = (SettingsTemplateModel.TextEntry) options.entries().stream()
                .filter(entry -> entry.id().equals("name")).findFirst().orElseThrow();
        name.setter().accept("");
        assertFalse(coordinator.saveAll().success());
        assertTrue(coordinator.dirty());
        coordinator.reset(LabControlsSettingsSource.CATEGORY);
        assertEquals("S01", name.getter().get());
        assertFalse(coordinator.dirty());
    }

    private ModuleSettingsPanelModel openPage(PropertyModuleConfigStore store) {
        var context = new ModuleSettingsContext() {
            public SettingsCoordinator settingsCoordinator() { return coordinator; }
            public void showStatus(UiText message, long durationMillis) {}
        };
        var registry = new TianshuSettingsRegistry();
        new LabControlsSettingsSource(store, layer::set).contribute(registry, context);
        var panel = new ModuleSettingsPanelModel();
        registry.find(LabControlsSettingsSource.CATEGORY).panelFactory().build(panel, context);
        return panel;
    }

    private static <T> T template(ModuleSettingsPanelModel panel, Class<T> type) {
        return panel.templates().stream().filter(type::isInstance).map(type::cast).findFirst().orElseThrow();
    }
}
