package com.rheinmetal.tianshu.presence.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudSurface;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload.Message;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload.Phase;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload.Role;

/**
 * Sample messages for the layout editor, so a bubble size can be judged against real text.
 *
 * <p>The editor must show what the player will get, not a coloured rectangle: three messages of different lengths,
 * including one that has to wrap, are what make a font scale or a bubble width an informed choice. The samples go
 * through the same feed and the same renderer as real replies, so the preview cannot drift from the HUD — it
 * <em>is</em> the HUD, fed with stand-in text and the draft settings.</p>
 */
public final class ReplyPreview {
    private static final String SOURCE = "preview";
    private static final String TURN = "preview-turn";
    private static final long OPENED_AGO_MS = 60_000L;
    private static final long ENTER_SETTLED_MS = 1_000L;
    private static final long FEED_REBUILD_MS = 1_000L;
    private static final long[] AGES = {3_000L, 2_000L, 1_000L};
    private static final String[] SAMPLES = {
            "我在。需要我去砍树吗？",
            "背包里还有 3 个面包和一把铁镐。",
            "这句话故意长一些，用来量换行之后的宽度、行距和气泡的圆角，看字号是否还读得舒服。"
    };

    private final PresenceHudSettings settings;
    private final ReplyBubbleRenderer renderer;
    private ReplyFeed feed;
    private long feedBuiltAt = Long.MIN_VALUE;

    /**
     * @param settings the draft settings, so the preview shows edits that have not been saved yet
     */
    public ReplyPreview(PresenceHudSettings settings) {
        this.settings = settings;
        this.renderer = new ReplyBubbleRenderer(settings);
    }

    /** Draws the samples where the reply area is; called once per frame by the editor. */
    public void render(HudSurface surface, long wallMillis) {
        if (feed == null || wallMillis - feedBuiltAt > FEED_REBUILD_MS) {
            feed = feed(wallMillis);
            feedBuiltAt = wallMillis;
        }
        renderer.render(surface, feed, wallMillis);
    }

    /** A feed holding the three samples, timed so the enter animation has already finished. */
    static ReplyFeed feed(long now) {
        ReplyFeed feed = new ReplyFeed();
        long openedAt = now - OPENED_AGO_MS;
        feed.open(openedAt);
        long acceptedAt = now - ENTER_SETTLED_MS;
        for (int i = 0; i < SAMPLES.length; i++) {
            long startedAt = acceptedAt - AGES[i];
            if (startedAt < openedAt) startedAt = openedAt + 1;
            Message message = new Message(TURN, TURN + "-" + i, Role.PARTNER, "天枢", "", startedAt);
            feed.accept(SOURCE, new PresenceReplyPayload(message, i + 1L, Phase.COMPLETE, SAMPLES[i]), acceptedAt);
        }
        return feed;
    }

    /** Whether the settings currently hide replies; the editor still previews, this is only for callers. */
    public boolean visible() {
        return settings.repliesEnabled();
    }
}