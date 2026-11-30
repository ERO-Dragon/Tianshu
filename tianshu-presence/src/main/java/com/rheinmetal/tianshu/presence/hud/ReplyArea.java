package com.rheinmetal.tianshu.presence.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Bounds;

/** New messages sit at the bottom right of the configured area. */
public final class ReplyArea {
    private ReplyArea() {}

    public static Bounds resolve(PresenceHudSettings settings, int w, int h) {
        return resolve(settings.replyOption(ReplyOption.RIGHT), settings.replyOption(ReplyOption.BOTTOM),
                settings.replyOption(ReplyOption.WIDTH), settings.replyOption(ReplyOption.HEIGHT), w, h);
    }

    public static Bounds resolve(double right, double bottom, double width, double height, int w, int h) {
        double boxWidth = width * w / 100;
        double boxHeight = height * h / 100;
        return new Bounds(Math.max(0, right * w / 100 - boxWidth), Math.max(0, bottom * h / 100 - boxHeight),
                boxWidth, boxHeight);
    }
}
