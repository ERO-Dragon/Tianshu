package com.rheinmetal.tianshu.presence.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudSurface;
import com.rheinmetal.tianshu.presence.PresenceTextProvider;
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
 *
 * <p>The text itself is translated, like every other word presence shows: an English client must not open the editor
 * and find Chinese sample lines. The keys live in presence's own shards, and the built-in fallbacks are English so a
 * removed or incomplete shard still previews something readable instead of raw keys.</p>
 */
public final class ReplyPreview {
    private static final String SOURCE = "preview";
    private static final String TURN = "preview-turn";
    private static final long OPENED_AGO_MS = 60_000L;
    private static final long ENTER_SETTLED_MS = 1_000L;
    private static final long FEED_REBUILD_MS = 1_000L;
    private static final long[] AGES = {3_000L, 2_000L, 1_000L};
    private static final String[] SAMPLE_KEYS = {
            "tianshu.presence.preview.sample.short",
            "tianshu.presence.preview.sample.medium",
            "tianshu.presence.preview.sample.long"
    };
    private static final String[] SAMPLE_FALLBACKS = {
            "I'm here. Should I go and cut some wood?",
            "Three loaves of bread and an iron pickaxe are still in the bag.",
            "This line is deliberately long, so you can judge the width after wrapping, the line spacing and the "
                    + "bubble's corners, and whether the text still reads comfortably at this size."
    };
    private static final String NAME_KEY = "tianshu.presence.preview.name";
    private static final String NAME_FALLBACK = "Tianshu";

    private final PresenceHudSettings settings;
    private final PresenceTextProvider texts;
    private final ReplyBubbleRenderer renderer;
    private ReplyFeed feed;
    private long feedBuiltAt = Long.MIN_VALUE;

    /**
     * @param settings the draft settings, so the preview shows edits that have not been saved yet
     * @param texts    the platform's text port, so the samples follow the player's language
     */
    public ReplyPreview(PresenceHudSettings settings, PresenceTextProvider texts) {
        this.settings = settings;
        this.texts = texts == null ? PresenceTextProvider.NOOP : texts;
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

    /** A feed holding the samples, timed so the enter animation has already finished. */
    ReplyFeed feed(long now) {
        ReplyFeed feed = new ReplyFeed();
        long openedAt = now - OPENED_AGO_MS;
        feed.open(openedAt);
        long acceptedAt = now - ENTER_SETTLED_MS;
        String name = resolve(NAME_KEY, NAME_FALLBACK);
        for (int i = 0; i < SAMPLE_KEYS.length; i++) {
            long startedAt = acceptedAt - AGES[i];
            if (startedAt < openedAt) startedAt = openedAt + 1;
            Message message = new Message(TURN, TURN + "-" + i, Role.PARTNER, name, "", startedAt);
            String text = resolve(SAMPLE_KEYS[i], SAMPLE_FALLBACKS[i]);
            feed.accept(SOURCE, new PresenceReplyPayload(message, i + 1L, Phase.COMPLETE, text), acceptedAt);
        }
        return feed;
    }

    private String resolve(String key, String fallback) {
        return texts.exists(key) ? texts.text(key) : fallback;
    }

    /** Whether the settings currently hide replies; the editor still previews, this is only for callers. */
    public boolean visible() {
        return settings.repliesEnabled();
    }
}