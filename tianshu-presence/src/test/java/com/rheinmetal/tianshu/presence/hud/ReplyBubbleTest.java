package com.rheinmetal.tianshu.presence.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudProgram;
import com.rheinmetal.tianshu.api.client.host.hud.ScalableTextSurface;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload.Message;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload.Phase;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload.Role;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReplyBubbleTest {
    final ReplyFeed feed = new ReplyFeed();
    final Message message = new Message("turn", "answer", Role.PARTNER, "AX", "", 100);
    final Surface surface = new Surface();
    final ReplyBubbleRenderer renderer = new ReplyBubbleRenderer(PresenceHudSettings.ENABLED);

    @Test
    void areaPositionAndDimensionsAreScreenRelative() {
        var bounds = ReplyArea.resolve(90, 80, 30, 25, 1000, 800);
        assertEquals(600, bounds.left());
        assertEquals(440, bounds.top());
        assertEquals(300, bounds.width());
        assertEquals(200, bounds.height());
        assertEquals(new com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Bounds(1200, 880, 600, 400),
                ReplyArea.resolve(90, 80, 30, 25, 2000, 1600));
    }

    @Test
    void mixedWidthGlyphsKeepTheirOriginAndScaleAcrossAppendWrapAndCompletion() {
        feed.open(100);
        send(1, Phase.APPEND, "钻i");
        draw(301);
        Draw first = surface.draws.get(0);
        Draw author = surface.draws.get(1);
        String full = "钻i" + "石".repeat(12);
        send(2, Phase.APPEND, full.substring(2));
        draw(302);
        assertTrue(surface.draws.size() > 2);
        assertTrue(surface.draws.get(0).text.startsWith(first.text));
        for (Draw row : surface.draws.subList(0, surface.draws.size() - 1)) {
            assertEquals(first.x, row.x);
            assertEquals(first.scale, row.scale);
        }
        assertEquals(author, surface.draws.get(surface.draws.size() - 1));
        List<Draw> wrapped = List.copyOf(surface.draws);
        int measured = surface.measures;
        send(3, Phase.COMPLETE, full);
        draw(303);
        assertEquals(wrapped, surface.draws);
        draw(2000);
        assertEquals(measured, surface.measures);
        surface.revision++;
        draw(2001);
        assertTrue(surface.measures > measured);
    }

    @Test
    void longSpeakerNamesAreEllipsizedInsideTheirReservedWidth() {
        feed.open(100);
        Message longName = new Message("turn", "long-name", Role.PARTNER,
                "伙伴名称非常长需要在署名区域被截断", "", 100);
        feed.accept("producer", new PresenceReplyPayload(longName, 1, Phase.APPEND, "reply"), 101);
        draw(301);

        Draw author = surface.draws.stream().filter(draw -> draw.text.endsWith("…")).findFirst().orElseThrow();
        assertTrue(author.text.length() < longName.name().length());
        assertTrue(surface.textWidth(author.text, author.scale) <= 40);
        assertTrue(surface.draws.stream().anyMatch(draw -> draw.text.equals("reply")));
    }

    @Test
    void areaHeightControlsStackAndHiddenStreamsKeepTheirPlace() {
        feed.open(100);
        List<Message> speakers = List.of("a", "b", "c", "d").stream()
                .map(id -> new Message("turn", id, Role.PARTNER, id, "", 100)).toList();
        for (Message speaker : speakers) {
            feed.accept("lab", new PresenceReplyPayload(speaker, 1, Phase.APPEND, speaker.name()), 101);
        }
        surface.height = 400;
        draw(301);
        assertEquals(List.of("d","c","b","a"), surface.bodies());
        surface.height = 240;
        feed.accept("lab", new PresenceReplyPayload(speakers.get(0), 2, Phase.APPEND, "!"), 102);
        draw(302);
        assertEquals(List.of("d","c"), surface.bodies());
        feed.accept("lab", new PresenceReplyPayload(speakers.get(2), 2, Phase.CANCEL, ""), 103);
        draw(303);
        assertEquals(List.of("d","b"), surface.bodies());
        surface.height = 400;
        draw(304);
        assertEquals(List.of("d","b","a!"), surface.bodies());
        feed.accept("lab", new PresenceReplyPayload(speakers.get(1), 2, Phase.COMPLETE, "b"), 105);
        draw(7000);
        assertEquals(List.of("d","a!"), surface.bodies());
        draw(31000);
        assertTrue(surface.draws.isEmpty());
    }

    @Test
    void staleDeltasCancellationExpiryAndWorldChangesCannotReviveText() {
        feed.open(100);
        send(1, Phase.APPEND, "first");
        send(1, Phase.APPEND, "duplicate");
        assertEquals("first", feed.visible(100, 1000).get(0).text());
        send(4, Phase.COMPLETE, "final");
        send(5, Phase.APPEND, "late");
        assertEquals("final", feed.visible(200, 1000).get(0).text());
        assertTrue(feed.visible(1500, 1000).isEmpty());
        send(6, Phase.COMPLETE, "late");
        assertTrue(feed.visible(1500, 1000).isEmpty());
        feed.open(100);
        send(1, Phase.APPEND, "partial");
        send(2, Phase.CANCEL, "");
        send(3, Phase.COMPLETE, "late");
        assertTrue(feed.visible(1500, 1000).isEmpty());
        feed.open(101);
        send(1, Phase.COMPLETE, "old world");
        assertTrue(feed.visible(1500, 1000).isEmpty());
    }

    private void send(int seq, Phase phase, String text) {
        feed.accept("producer", new PresenceReplyPayload(message, seq, phase, text), 100 + seq);
    }

    private void draw(long now) {
        surface.draws.clear();
        renderer.render(surface, feed, now);
    }

    @Test
    void streamEntersOnceAndFadesInPlaceAfterCompletion() {
        feed.open(100);
        send(1, Phase.APPEND, "a");
        draw(101);
        assertTrue(surface.draws.isEmpty());
        draw(151);
        Draw entering = surface.draws.get(0);
        assertTrue(entering.alpha > 0 && entering.alpha < 255);
        feed.accept("producer", new PresenceReplyPayload(message, 2, Phase.APPEND, "b"), 200);
        draw(301);
        Draw settled = surface.draws.get(0);
        assertEquals("ab", settled.text);
        assertEquals(255, settled.alpha);
        assertTrue(settled.y < entering.y);
        feed.accept("producer", new PresenceReplyPayload(message, 3, Phase.COMPLETE, "ab"), 400);
        draw(400);
        assertEquals(settled, surface.draws.get(0));
        draw(400 + PresenceHudSettings.ENABLED.replyHoldMillis() + ReplyFeed.FADE_MS / 2);
        Draw fading = surface.draws.get(0);
        assertEquals(settled.y, fading.y);
        assertEquals(128, fading.alpha);
    }

    record Draw(String text, float x, float scale, float y, int alpha) {}

    static final class Surface implements ScalableTextSurface {
        final List<Draw> draws = new ArrayList<>();
        int measures;
        int height = 240;
        long revision;
        List<String> bodies() {
            return draws.stream().filter(draw -> draw.scale == 1f).map(Draw::text).toList();
        }
        public int width() { return 400; }
        public int height() { return height; }
        public int lineHeight() { return 9; }
        public long textMetricsRevision() { return revision; }
        public int textWidth(String text) { return Math.round(textWidth(text, 1)); }
        public float textWidth(String text, float scale) {
            measures++;
            return (float) text.codePoints().map(c -> c > 127 ? 9 : 3).sum() * scale;
        }
        public void text(String text, float x, float y, int color, boolean shadow, float scale) {
            draws.add(new Draw(text, x, scale, y, color >>> 24));
        }
        public void text(String text, float x, float y, int argb, boolean shadow) { fail(); }
        public void fill(float x, float y, float r, float b, int color) {}
        public void blit(String id, float x, float y, float w, float h, float rot, float scale, float alpha) {}
        public <P> void shaderRect(HudProgram<P> program, float x, float y, float r, float b, P params) {}
    }
}
