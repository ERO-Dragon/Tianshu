package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.settings.layout.SettingsViewport;
import com.rheinmetal.tianshu.client.settings.model.ModuleSettingsPanelModel;
import com.rheinmetal.tianshu.mc.ui.TestInput;
import net.minecraft.client.gui.components.Button;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class VanillaSettingsActionsTest {
    private final TianshuSettingsScreen screen = new TianshuSettingsScreen(null, null, null, null, null);
    private final UiText label = UiText.literal("test");

    @Test
    void existingButtonsFollowPlaybackAndInputChanges() {
        var playing = new AtomicBoolean();
        var valid = new AtomicBoolean(true);
        var starts = new AtomicInteger();
        var panel = new ModuleSettingsPanelModel();
        panel.compound("preview", label, null, actions -> actions
                .button("start", label, starts::incrementAndGet, () -> valid.get() && !playing.get())
                .button("stop", label, () -> {}, playing::get), null);
        render(panel);
        var buttons = screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast).toList();
        assertEquals(2, buttons.size());
        var start = buttons.getFirst();
        var stop = buttons.getLast();
        assertTrue(start.active);
        assertFalse(stop.active);
        playing.set(true);
        start.onPress(TestInput.leftClick());
        assertEquals(0, starts.get());
        screen.tick();
        assertFalse(start.active);
        assertTrue(stop.active);
        playing.set(false);
        valid.set(false);
        screen.tick();
        assertFalse(start.active);
        assertFalse(stop.active);
        valid.set(true);
        screen.tick();
        assertTrue(start.active);
        assertFalse(stop.active);
    }

    @Test
    void hiddenAndEmptyActionsConsumeNoSpaceBetweenOptionsAndStatus() {
        var status = new ModuleSettingsPanelModel();
        status.status("group", label, rows -> rows.row("row", label, () -> label));
        int expected = render(status).contentHeight();
        var empty = new ModuleSettingsPanelModel();
        empty.compound("group", label, null, null, rows -> rows.row("row", label, () -> label));
        assertEquals(expected, render(empty).contentHeight());
        var hidden = new ModuleSettingsPanelModel();
        hidden.compound("group", label, null, actions -> actions.button("hidden", label, () -> {}, () -> true, () -> false),
                rows -> rows.row("row", label, () -> label));
        assertEquals(expected, render(hidden).contentHeight());
    }

    private SettingsRenderResult render(ModuleSettingsPanelModel panel) {
        return new VanillaModuleSettingsRenderer().render(screen, null, 0, 0, 300,
                new SettingsViewport(0, 300, 0), panel.templates());
    }
}
