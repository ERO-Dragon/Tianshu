package com.rheinmetal.tianshu.presence.settings;

import com.rheinmetal.tianshu.api.client.host.hud.HudAnchorView;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor;
import com.rheinmetal.tianshu.presence.hud.PresenceHudVisualPreset;
import com.rheinmetal.tianshu.presence.hud.ReplyOption;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The layout editor is a modal: its Close discards, its Save hands over.
 *
 * <p>Everything the editor can change has to obey that, not just the dragged box. A slider that writes straight into
 * the settings page's draft survives the discard: the player presses Esc, the position comes back, and the font they
 * tried out is quietly waiting to be saved later.</p>
 */
class PresenceLayoutEditorDraftTest {

    @Test
    void slidersStayInTheEditorsOwnDraftUntilSave() {
        FakeAccess access = new FakeAccess();
        PresenceSettingsSession session = new PresenceSettingsSession(access);
        HudLayoutEditor.Element reply = replyElement(session);
        double before = session.replyOptions.get(ReplyOption.FONT).get();

        adjustment(reply, 1).setter().accept(160);

        assertEquals(before, session.replyOptions.get(ReplyOption.FONT).get(), 1e-9,
                "moving a slider must not touch the page's draft");

        reply.apply();

        assertEquals(160, session.replyOptions.get(ReplyOption.FONT).get(), 1e-9,
                "the editor's Save hands the whole draft over at once");
    }

    @Test
    void draggingTheBoxAlsoStaysInTheEditorsOwnDraftUntilSave() {
        FakeAccess access = new FakeAccess();
        PresenceSettingsSession session = new PresenceSettingsSession(access);
        HudLayoutEditor.Element reply = replyElement(session);
        double before = session.replyOptions.get(ReplyOption.WIDTH).get();

        reply.update(new HudLayoutEditor.Bounds(100, 100, 300, 120), 1920, 1080);

        assertEquals(before, session.replyOptions.get(ReplyOption.WIDTH).get(), 1e-9,
                "a dragged box is a draft too");

        reply.apply();
        assertEquals((double) ReplyOption.WIDTH.min, session.replyOptions.get(ReplyOption.WIDTH).get(), 1e-6,
                "saving hands the box over, clamped to the option's own range");
    }

    @Test
    void thePanelExposesTheFourNumbersThatNeedThePicture() {
        PresenceSettingsSession session = new PresenceSettingsSession(new FakeAccess());
        List<HudLayoutEditor.Adjustment> rows = replyElement(session).adjustments(1920, 1080);

        assertEquals(4, rows.size());
        assertFalse(rows.stream().anyMatch(row -> row.labelKey().contains("width")),
                "geometry is dragged, not typed");
    }

    private static HudLayoutEditor.Element replyElement(PresenceSettingsSession session) {
        CapturingEditor editor = new CapturingEditor();
        PresenceLayoutEditor.open(editor, session, com.rheinmetal.tianshu.presence.PresenceTextProvider.NOOP);
        assertFalse(editor.elements.isEmpty(), "replies are enabled, so the reply element must be offered");
        return editor.elements.get(0);
    }

    private static HudLayoutEditor.Adjustment adjustment(HudLayoutEditor.Element element, int index) {
        List<HudLayoutEditor.Adjustment> rows = element.adjustments(1920, 1080);
        return rows.get(index);
    }

    /** Records the elements the feature offers; the platform's screen is not involved. */
    private static final class CapturingEditor implements HudLayoutEditor {
        final List<Element> elements = new ArrayList<>();

        public void openLayout(List<Element> elements) {
            this.elements.clear();
            this.elements.addAll(elements);
        }

        public void open(HudAnchorView view) {
        }
    }

    /** An in-memory settings page: what the session reads and what a save would write. */
    private static final class FakeAccess implements PresenceSettingsAccess {
        boolean hudEnabled = true;
        boolean iconEnabled = true;
        boolean repliesEnabled = true;
        double iconSize = 28;
        double x = 0.5;
        double y = -1;
        PresenceHudVisualPreset preset = PresenceHudVisualPreset.PRESET_FOUR;
        final Map<ReplyOption, Double> replies = new EnumMap<>(ReplyOption.class);
        boolean saved;

        FakeAccess() {
            for (ReplyOption option : ReplyOption.values()) {
                replies.put(option, (double) option.initial);
            }
        }

        public boolean hudEnabled() { return hudEnabled; }
        public boolean iconEnabled() { return iconEnabled; }
        public boolean repliesEnabled() { return repliesEnabled; }
        public double iconSizePixels() { return iconSize; }
        public double iconPositionX() { return x; }
        public double iconPositionY() { return y; }
        public PresenceHudVisualPreset visualPreset() { return preset; }
        public double replyOption(ReplyOption option) { return replies.get(option); }

        public void setHudEnabled(boolean enabled) { hudEnabled = enabled; }
        public void setRepliesEnabled(boolean enabled) { repliesEnabled = enabled; }
        public void setReplyOption(ReplyOption option, double value) { replies.put(option, value); }
        public void setIconEnabled(boolean enabled) { iconEnabled = enabled; }
        public void setIconSizePixels(double size) { iconSize = size; }
        public void setVisualPreset(PresenceHudVisualPreset value) { preset = value; }
        public void setIconPositionX(double position) { x = position; }
        public void setIconPositionY(double position) { y = position; }
        public void save() { saved = true; }
    }
}