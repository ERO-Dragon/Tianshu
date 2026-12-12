package com.rheinmetal.tianshu.presence.settings;

import com.rheinmetal.tianshu.api.client.host.hud.HudAnchorEditor;
import com.rheinmetal.tianshu.api.client.host.hud.HudAnchorPoint;
import com.rheinmetal.tianshu.api.client.host.hud.HudAnchorView;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Bounds;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Limits;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor;
import com.rheinmetal.tianshu.api.client.host.hud.HudSurface;
import com.rheinmetal.tianshu.presence.PresenceTextProvider;
import com.rheinmetal.tianshu.presence.hud.PresenceHudLayout;
import com.rheinmetal.tianshu.presence.hud.PresenceHudSettings;
import com.rheinmetal.tianshu.presence.hud.ReplyArea;
import com.rheinmetal.tianshu.presence.hud.ReplyOption;
import com.rheinmetal.tianshu.presence.hud.ReplyPreview;

import java.util.ArrayList;
import java.util.List;

final class PresenceLayoutEditor {
    private PresenceLayoutEditor() {}

    static void open(HudAnchorEditor anchorEditor, PresenceSettingsSession session, PresenceTextProvider texts) {
        if (anchorEditor instanceof HudLayoutEditor editor) {
            List<HudLayoutEditor.Element> elements = new ArrayList<>();
            if (session.repliesEnabled.get()) elements.add(new ReplyRegionDraft(session, texts));
            if (session.iconEnabled.get()) elements.add(new IconDraft(session));
            editor.openLayout(elements);
        } else if (session.iconEnabled.get()) {
            anchorEditor.open(new IconDraft(session));
        }
    }

    private static final class IconDraft implements HudLayoutEditor.Element, HudAnchorView {
        private final PresenceSettingsSession session;
        private double x, y, size;

        IconDraft(PresenceSettingsSession session) {
            this.session = session;
            x = session.positionX.get();
            y = session.positionY.get();
            size = session.iconSize.get();
        }

        public String labelKey() { return "tianshu.gui.presence.section.icon_style"; }
        public double normalizedX() { return x; }
        public double normalizedY() { return y; }

        public HudAnchorPoint resolve(double x, double y, int w, int h) {
            var layout = PresenceHudLayout.resolve(x, y, size, w, h);
            return new HudAnchorPoint(layout.centerX(), layout.centerY(), layout.sizePixels(), layout.defaultAnchor());
        }

        public Bounds resolve(int w, int h) {
            var p = resolve(x, y, w, h);
            return new Bounds(p.centreX() - p.sizePixels() / 2, p.centreY() - p.sizePixels() / 2,
                    p.sizePixels(), p.sizePixels());
        }

        public Limits limits(int w, int h) {
            double min = PresenceHudSettings.MIN_ICON_SIZE_PIXELS;
            double max = PresenceHudSettings.MAX_ICON_SIZE_PIXELS;
            return new Limits(min, max, min, max, true);
        }

        public void update(Bounds box, int w, int h) {
            size = box.width();
            x = (box.left() + size / 2) / w;
            y = (box.top() + size / 2) / h;
        }

        public void apply(double x, double y) {
            session.positionX.set(x);
            session.positionY.set(y);
        }

        public void apply() {
            apply(x, y);
            session.iconSize.set(size);
        }
    }

    private static final class ReplyRegionDraft implements HudLayoutEditor.Element {
        /** The numbers that only make sense next to the bubbles; the box itself is dragged, not typed. */
        private static final List<ReplyOption> PANEL_OPTIONS =
                List.of(ReplyOption.SIZE, ReplyOption.FONT, ReplyOption.OPACITY, ReplyOption.HOLD);

        private final PresenceSettingsSession session;
        private final ReplyPreview preview;
        /**
         * Every editable value lives here until the editor's own Save.
         *
         * <p>Closing the editor is a discard, so nothing may reach the settings page while the box is being dragged
         * or a slider moved: a value written straight into the page's draft would survive the discard and be applied
         * by a later Save that the player never meant to include it in.</p>
         */
        private double right, bottom, width, height;
        private double size, font, opacity, hold;

        ReplyRegionDraft(PresenceSettingsSession session, PresenceTextProvider texts) {
            this.session = session;
            this.preview = new ReplyPreview(new DraftSettings(), texts);
            right = session.replyOptions.get(ReplyOption.RIGHT).get();
            bottom = session.replyOptions.get(ReplyOption.BOTTOM).get();
            width = session.replyOptions.get(ReplyOption.WIDTH).get();
            height = session.replyOptions.get(ReplyOption.HEIGHT).get();
            size = session.replyOptions.get(ReplyOption.SIZE).get();
            font = session.replyOptions.get(ReplyOption.FONT).get();
            opacity = session.replyOptions.get(ReplyOption.OPACITY).get();
            hold = session.replyOptions.get(ReplyOption.HOLD).get();
        }

        public String labelKey() { return "tianshu.gui.presence.section.reply"; }
        public Bounds resolve(int w, int h) { return ReplyArea.resolve(right, bottom, width, height, w, h); }

        public Limits limits(int w, int h) {
            return new Limits(w * ReplyOption.WIDTH.min / 100d, w * ReplyOption.WIDTH.max / 100d,
                    h * ReplyOption.HEIGHT.min / 100d, h * ReplyOption.HEIGHT.max / 100d, false);
        }

        public void update(Bounds box, int w, int h) {
            right = box.right() * 100 / w;
            bottom = box.bottom() * 100 / h;
            width = box.width() * 100 / w;
            height = box.height() * 100 / h;
        }

        @Override
        public List<HudLayoutEditor.Adjustment> adjustments(int w, int h) {
            List<HudLayoutEditor.Adjustment> rows = new ArrayList<>(PANEL_OPTIONS.size());
            for (ReplyOption option : PANEL_OPTIONS) {
                rows.add(new HudLayoutEditor.Adjustment(
                        labelKey(option),
                        option.min, option.max, true,
                        () -> current(option),
                        value -> assign(option, option.clamp(value))));
            }
            return rows;
        }

        @Override
        public void renderPreview(HudSurface surface, Bounds box, long wallMillis) {
            preview.render(surface, wallMillis);
        }

        /** Spelled out per option: a key assembled at runtime is invisible to the language check. */
        private static String labelKey(ReplyOption option) {
            return switch (option) {
                case SIZE -> "tianshu.gui.presence.option.reply_size";
                case FONT -> "tianshu.gui.presence.option.reply_font";
                case OPACITY -> "tianshu.gui.presence.option.reply_opacity";
                case HOLD -> "tianshu.gui.presence.option.reply_hold";
                default -> throw new IllegalArgumentException(option.name());
            };
        }

        /** The draft's value for any of the reply numbers, saved or not. */
        private double current(ReplyOption option) {
            return switch (option) {
                case RIGHT -> right;
                case BOTTOM -> bottom;
                case WIDTH -> width;
                case HEIGHT -> height;
                case SIZE -> size;
                case FONT -> font;
                case OPACITY -> opacity;
                case HOLD -> hold;
            };
        }

        private void assign(ReplyOption option, double value) {
            switch (option) {
                case RIGHT -> right = value;
                case BOTTOM -> bottom = value;
                case WIDTH -> width = value;
                case HEIGHT -> height = value;
                case SIZE -> size = value;
                case FONT -> font = value;
                case OPACITY -> opacity = value;
                case HOLD -> hold = value;
            }
        }

        /** Hands the whole draft over at once, on the editor's Save; closing never calls this. */
        public void apply() {
            for (ReplyOption option : ReplyOption.values()) {
                session.replyOptions.get(option).set(option.clamp(current(option)));
            }
        }

        /**
         * The HUD settings as the draft currently has them, so the preview follows unsaved edits.
         *
         * <p>It reads this draft's own fields for every number, never the session: the preview has to show the box the
         * player is dragging and the font they are dialling, not the last saved pair.</p>
         */
        private final class DraftSettings implements PresenceHudSettings {
            @Override
            public double replyOption(ReplyOption option) {
                return current(option);
            }
        }
    }
}