package com.rheinmetal.tianshu.presence.settings;

import com.rheinmetal.tianshu.api.client.host.hud.HudAnchorEditor;
import com.rheinmetal.tianshu.api.client.host.hud.HudAnchorPoint;
import com.rheinmetal.tianshu.api.client.host.hud.HudAnchorView;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Bounds;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Limits;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor;
import com.rheinmetal.tianshu.presence.hud.PresenceHudLayout;
import com.rheinmetal.tianshu.presence.hud.PresenceHudSettings;
import com.rheinmetal.tianshu.presence.hud.ReplyArea;
import com.rheinmetal.tianshu.presence.hud.ReplyOption;

import java.util.ArrayList;
import java.util.List;

final class PresenceLayoutEditor {
    private PresenceLayoutEditor() {}

    static void open(HudAnchorEditor anchorEditor, PresenceSettingsSession session) {
        if (anchorEditor instanceof HudLayoutEditor editor) {
            List<HudLayoutEditor.Element> elements = new ArrayList<>();
            if (session.repliesEnabled.get()) elements.add(new ReplyRegionDraft(session));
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
        private final PresenceSettingsSession session;
        private double right, bottom, width, height;

        ReplyRegionDraft(PresenceSettingsSession session) {
            this.session = session;
            right = session.replyOptions.get(ReplyOption.RIGHT).get();
            bottom = session.replyOptions.get(ReplyOption.BOTTOM).get();
            width = session.replyOptions.get(ReplyOption.WIDTH).get();
            height = session.replyOptions.get(ReplyOption.HEIGHT).get();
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

        public void apply() {
            session.replyOptions.get(ReplyOption.RIGHT).set(right);
            session.replyOptions.get(ReplyOption.BOTTOM).set(bottom);
            session.replyOptions.get(ReplyOption.WIDTH).set(width);
            session.replyOptions.get(ReplyOption.HEIGHT).set(height);
        }
    }
}
