package com.rheinmetal.tianshu.presence.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudSurface;
import com.rheinmetal.tianshu.api.client.host.hud.ScalableTextSurface;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload.Role;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** All positions are logical GUI pixels. Streaming never participates in horizontal sizing. */
final class ReplyBubbleRenderer {
    static final long ENTER_MS = 200;
    private final PresenceHudSettings settings;
    private final Map<ReplyFeed.Key, Layout> layouts = new HashMap<>();
    private long frame;

    ReplyBubbleRenderer(PresenceHudSettings settings) {
        this.settings = settings;
    }

    void reset() {
        layouts.clear();
    }

    void render(HudSurface surface, ReplyFeed feed, long now) {
        long hold = settings.replyHoldMillis();
        List<ReplyFeed.Entry> entries = feed.visible(now, hold);
        if (entries.isEmpty()) {
            if (!layouts.isEmpty()) reset();
            return;
        }
        var area = ReplyArea.resolve(settings, surface.width(), surface.height());
        float width = (float) area.width();
        float height = (float) area.height();
        float size = percent(1, ReplyOption.SIZE);
        float scale = surface instanceof ScalableTextSurface ? percent(1, ReplyOption.FONT) : 1;
        float line = surface instanceof ScalableTextSurface scaled ? scaled.lineHeight(scale) : surface.lineHeight();
        if (line <= 0 || height < line || width < 1) {
            reset();
            return;
        }
        float padY = Math.min(6 * size, (height - line) / 2);
        float padX = Math.min(8 * size, width / 8);
        float right = (float) area.right();
        float bottom = (float) area.bottom();
        float top = bottom - height;
        long revision = surface instanceof ScalableTextSurface scaled ? scaled.textMetricsRevision() : 0;
        frame++;
        int measured = 0;
        for (int i = entries.size() - 1; i >= 0 && bottom - top + .001f >= 2 * padY + line; i--) {
            ReplyFeed.Entry entry = entries.get(i);
            Layout layout = layouts.computeIfAbsent(entry.key(), ignored -> new Layout());
            layout.frame = frame;
            measured++;
            layout.update(surface, entry, width - 2 * padX, scale, size, revision);
            int count = Math.min(layout.lines.size(), (int) ((height - 2 * padY + .001f) / line));
            float h = 2 * padY + count * line;
            if (count == 0 || bottom - h < top - .001f) break;
            float remaining = 1f - clamp01((now - entry.receivedAt()) / (float) ENTER_MS);
            float slide = remaining * remaining * remaining;
            float exitOpacity = entry.complete()
                    ? clamp01(1f - (now - entry.updatedAt() - hold) / (float) ReplyFeed.FADE_MS) : 1f;
            float fade = (1f - slide) * exitOpacity;
            float slotBottom = bottom;
            bottom -= h + 6 * size;
            if (fade * 255 <= 3) continue;
            boolean compact = entry.message().role() == Role.PLAYER && !entry.streamed() && layout.lines.size() == 1;
            float left = compact ? right - 2 * padX - layout.authorSpace - layout.tailWidth : right - width;
            // Reveal from the slot's lower edge. Its padding contains the entire text and icon during entry.
            float offset = slide * padY;
            float bubbleTop = slotBottom - h + offset;
            float y = bubbleTop + padY;
            int background = color(0x111c2a, percent(fade, ReplyOption.OPACITY));
            if ((background >>> 24) != 0) plate(surface, left, bubbleTop, right, slotBottom, size * 8, background);
            for (int n = layout.lines.size() - count; n < layout.lines.size(); n++) {
                draw(surface, layout.lines.get(n), left + padX, y, color(0xf1f7ff, fade), scale);
                y += line;
            }
            float end = right - padX;
            float authorY = slotBottom - padY - line + offset;
            if (layout.iconSize > 0) {
                float half = layout.iconSize / 2;
                float cy = authorY + line / 2;
                if (!entry.message().icon().isEmpty()) {
                    surface.blit(entry.message().icon(), end - half, cy, layout.iconSize, layout.iconSize, 0, 1, fade);
                } else if (entry.message().role() == Role.PLAYER) {
                    surface.fill(end - layout.iconSize, cy - half, end, cy + half, color(0xcde6ac, fade));
                } else {
                    int tint = color(0xb6edee, fade);
                    float cx = end - half;
                    for (int row = 0; row < layout.iconSize; row++) {
                        float dy = Math.abs(row + .5f - half) / half;
                        float arm = Math.max(.5f, half * (1 - dy) * (1 - dy));
                        surface.fill(cx - arm, cy - half + row, cx + arm, cy - half + row + 1, tint);
                    }
                }
                end -= layout.iconSize + size * 2;
            }
            int tint = entry.message().role() == Role.PLAYER ? 0xcde6ac : 0xb6edee;
            draw(surface, layout.name, end - layout.nameWidth, authorY, color(tint, fade), layout.nameScale);
        }
        if (layouts.size() > measured) layouts.values().removeIf(layout -> layout.frame != frame);
    }

    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private float percent(float value, ReplyOption option) {
        return (float) (value * settings.replyOption(option) / 100);
    }

    private static int color(int rgb, float opacity) {
        return Math.round(255 * opacity) << 24 | rgb;
    }

    // Non-overlapping scan lines keep a translucent rounded corner at the same opacity as the centre.
    private static void plate(HudSurface s, float x, float y, float r, float b, float radius, int color) {
        int k = (int) Math.min(radius, Math.min((r - x) / 2, (b - y) / 2));
        for (int i = 0; i < k; i++) {
            double dy = k - i - .5;
            int inset = Math.round((float) (k - Math.sqrt(k * k - dy * dy)));
            s.fill(x + inset, y + i, r - inset, y + i + 1, color);
            s.fill(x + inset, b - i - 1, r, b - i, color);
        }
        if (b - k > y + k) s.fill(x, y + k, r, b - k, color);
    }

    private static String truncateName(HudSurface surface, String source, float maximumWidth, float scale) {
        if (source.isEmpty() || measure(surface, source, scale) <= maximumWidth) return source;
        String ellipsis = "…";
        if (measure(surface, ellipsis, scale) > maximumWidth) return "";
        int end = source.length();
        while (end > 0) {
            end = source.offsetByCodePoints(end, -1);
            String candidate = source.substring(0, end) + ellipsis;
            if (measure(surface, candidate, scale) <= maximumWidth) return candidate;
        }
        return ellipsis;
    }

    private static float measure(HudSurface s, String text, float scale) {
        return s instanceof ScalableTextSurface scaled ? scaled.textWidth(text, scale) : s.textWidth(text);
    }

    private static void draw(HudSurface s, String text, float x, float y, int color, float scale) {
        if (s instanceof ScalableTextSurface scaled) scaled.text(text, x, y, color, true, scale);
        else s.text(text, x, y, color, true);
    }

    private static final class Layout {
        final List<String> lines = new ArrayList<>();
        String text = "";
        String name;
        float available, scale, size, nameWidth, nameScale, authorSpace, iconSize, tailWidth;
        long revision, frame;

        void update(HudSurface s, ReplyFeed.Entry entry, float available, float scale, float size, long revision) {
            boolean changed = name == null || this.available != available || this.scale != scale
                    || this.size != size || this.revision != revision;
            if (changed) {
                this.available = available;
                this.scale = scale;
                this.size = size;
                this.revision = revision;
                nameScale = s instanceof ScalableTextSurface ? scale * .85f : 1;
                float budget = available * .4f;
                iconSize = Math.round(Math.min(budget / 2, s.lineHeight() * Math.min(scale, size) * .85f));
                float iconSpace = iconSize > 0 ? iconSize + 2 * size : 0;
                name = truncateName(s, entry.message().name(), Math.max(0, budget - iconSpace), nameScale);
                nameWidth = measure(s, name, nameScale);
                authorSpace = iconSpace + nameWidth;
                if (authorSpace > 0) authorSpace += 3 * size;
            }
            String next = entry.text();
            if (!changed && text.equals(next)) return;
            int offset = text.length();
            if (changed || !next.startsWith(text)) {
                lines.clear();
                tailWidth = 0;
                offset = 0;
            }
            StringBuilder tail = new StringBuilder(lines.isEmpty() ? "" : lines.remove(lines.size() - 1));
            float limit = available - authorSpace;
            while (offset < next.length()) {
                int cp = next.codePointAt(offset);
                offset += Character.charCount(cp);
                if (cp == '\r') continue;
                if (cp == '\n') {
                    lines.add(tail.toString());
                    tail.setLength(0);
                    tailWidth = 0;
                    continue;
                }
                String glyph = Character.toString(cp);
                float advance = measure(s, glyph, scale);
                if (!tail.isEmpty() && tailWidth + advance > limit) {
                    lines.add(tail.toString());
                    tail.setLength(0);
                    tailWidth = 0;
                }
                if (advance <= limit) {
                    tail.append(glyph);
                    tailWidth += advance;
                }
            }
            lines.add(tail.toString());
            text = next;
        }
    }
}
