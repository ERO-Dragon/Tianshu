package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.settings.layout.SettingsViewport;
import com.rheinmetal.tianshu.client.settings.model.ModuleSettingsPanelModel;
import com.rheinmetal.tianshu.mc.ui.TestInput;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The action buttons a panel asks for, and the space the rows take when some of them are hidden.
 *
 * <p>The host here is a list, not a screen: 1.21.11's {@code Screen} constructor reads the client's font, so a screen
 * cannot be built in a test at all. What these cases are about — which buttons exist, whether each one is available,
 * and how much room the rows claim — lives in the renderer and in the model, and needs nothing else.</p>
 */
class VanillaSettingsActionsTest {
    private final RecordingHost host = new RecordingHost();
    private final UiText label = UiText.literal("test");

    @Test
    void existingButtonsFollowPlaybackAndInputChanges() {
        var playing = new java.util.concurrent.atomic.AtomicBoolean();
        var valid = new java.util.concurrent.atomic.AtomicBoolean(true);
        var starts = new java.util.concurrent.atomic.AtomicInteger();
        var panel = new ModuleSettingsPanelModel();
        panel.compound("preview", label, null, actions -> actions
                .button("start", label, starts::incrementAndGet, () -> valid.get() && !playing.get())
                .button("stop", label, () -> {}, playing::get), null);
        render(panel);
        var buttons = host.widgets.stream().filter(Button.class::isInstance).map(Button.class::cast).toList();
        assertEquals(2, buttons.size());
        var start = buttons.getFirst();
        var stop = buttons.getLast();
        assertTrue(start.active);
        assertFalse(stop.active);
        playing.set(true);
        start.onPress(TestInput.leftClick());
        assertEquals(0, starts.get());
        host.tick();
        assertFalse(start.active);
        assertTrue(stop.active);
        playing.set(false);
        valid.set(false);
        host.tick();
        assertFalse(start.active);
        assertFalse(stop.active);
        valid.set(true);
        host.tick();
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
        host.reset();
        return new VanillaModuleSettingsRenderer().renderInto(host, null, 0, 0, 300,
                new SettingsViewport(0, 300, 0), panel.templates());
    }

    /** Keeps what the page would have kept: the widgets, and the checks it re-runs every tick. */
    private static final class RecordingHost implements SettingsRenderHost {
        private final List<AbstractWidget> widgets = new ArrayList<>();
        private final List<Runnable> actionStates = new ArrayList<>();
        private final List<String> scrollRegions = new ArrayList<>();

        void reset() {
            widgets.clear();
            actionStates.clear();
            scrollRegions.clear();
        }

        void tick() {
            actionStates.forEach(Runnable::run);
        }

        @Override
        public void addSettingsWidget(AbstractWidget widget) {
            widgets.add(widget);
        }

        @Override
        public void trackActionState(Runnable update) {
            update.run();
            actionStates.add(update);
        }

        @Override
        public void requestRebuildCurrentPage() {
        }

        @Override
        public void showActionFailure(RuntimeException exception) {
            throw exception;
        }

        @Override
        public <T> void openSelectionPanel(UiText title, List<T> values, T selected, Function<T, UiText> labeler,
                                           Consumer<T> onSelect) {
        }

        @Override
        public AbstractWidget keyBindingRow(int x, int y, int width, net.minecraft.client.KeyMapping mapping) {
            throw new UnsupportedOperationException("no key-binding row is drawn by these cases");
        }

        @Override
        public int scrollOffsetFor(String regionId) {
            return 0;
        }

        @Override
        public int registerScrollRegion(String regionId, int contentHeight, int viewportHeight) {
            scrollRegions.add(regionId);
            return 0;
        }
    }
}
