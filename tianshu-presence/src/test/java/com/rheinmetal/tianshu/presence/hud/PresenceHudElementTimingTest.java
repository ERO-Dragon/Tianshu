package com.rheinmetal.tianshu.presence.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudSurface;
import com.rheinmetal.tianshu.presence.partner.PresencePartnerSnapshot;
import org.junit.jupiter.api.Test;

import com.rheinmetal.tianshu.presence.model.PresencePrimaryState;
import com.rheinmetal.tianshu.presence.status.PresenceHudDisplay;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PresenceHudElementTimingTest {
    @Test
    void leaseRingAdvancesBetweenFramesWithoutAnotherPartnerPush() {
        AtomicInteger arcs = new AtomicInteger();
        HudSurface surface = (HudSurface) Proxy.newProxyInstance(HudSurface.class.getClassLoader(),
                new Class<?>[]{HudSurface.class}, (proxy, method, args) -> {
                    if (method.getName().equals("shaderRect") && args[5] instanceof PresenceBadgeProgram.Params badge && badge.thickness() > 0) {
                        arcs.incrementAndGet();
                    }
                    return null;
                });
        var renderer = new PresencePartnerIconRenderer();
        var layout = PresenceHudLayout.resolve(null, 240, 240);
        var leased = new PresencePartnerSnapshot(true, "owner", "partner", "test:icon", false, 12000, 10000, 2000);
        renderer.render(surface, layout, leased, 100, 2000);
        renderer.render(surface, layout, leased, 260, 2160);
        assertEquals(1, arcs.get());
        arcs.set(0);
        renderer.render(surface, layout, leased, 10100, 12000);
        assertEquals(0, arcs.get());
    }

    @Test
    void returningFromAPreWinnerResumesTheOriginalDeadline() {
        var coverage = new ArrayList<Float>();
        HudSurface surface = (HudSurface) Proxy.newProxyInstance(HudSurface.class.getClassLoader(),
                new Class<?>[]{HudSurface.class}, (proxy, method, args) -> {
                    if (method.getName().equals("shaderRect") && args[5] instanceof PresenceBadgeProgram.Params badge
                            && badge.thickness() > 0) coverage.add(badge.coverage());
                    return null;
                });
        var renderer = new PresencePartnerIconRenderer();
        var layout = PresenceHudLayout.resolve(null, 240, 240);
        var diamond = new PresencePartnerSnapshot(true, "items", "diamond", "test:diamond", false, 11000, 10000, 1000);
        var scope = new PresencePartnerSnapshot(true, "tools", "scope", "test:scope", false, 0, 0, 5000);
        renderer.render(surface, layout, diamond, 0, 1000);
        renderer.render(surface, layout, diamond, 330, 1330);
        renderer.render(surface, layout, scope, 4000, 5000);
        renderer.render(surface, layout, scope, 4400, 5400);
        var restored = new PresencePartnerSnapshot(true, "items", "diamond", "test:diamond", false, 11000, 10000, 7000);
        renderer.render(surface, layout, restored, 6000, 7000);
        for (long dt : new long[]{16, 140, 218, 221, 400}) {
            coverage.clear();
            renderer.render(surface, layout, restored, 6000 + dt, 7000 + dt);
            assertEquals(1, coverage.size());
            assertEquals((4000 - dt) / 10000.0F, coverage.get(0), 0.0001F);
        }
        var renewed = new PresencePartnerSnapshot(true, "items", "diamond", "test:diamond", false, 17500, 10000, 7500);
        renderer.render(surface, layout, renewed, 6500, 7500);
        coverage.clear();
        renderer.render(surface, layout, renewed, 6610, 7610);
        assertEquals(1, coverage.size());
        assertTrue(coverage.get(0) > 0.36F && coverage.get(0) < 0.989F);
    }

    @Test
    void blockedStatesHideAnExistingBadgeImmediatelyAndPreserveTheLeaseDeadline() {
        AtomicInteger blits = new AtomicInteger();
        AtomicInteger ring = new AtomicInteger();
        HudSurface surface = (HudSurface) Proxy.newProxyInstance(HudSurface.class.getClassLoader(),
                new Class<?>[]{HudSurface.class}, (proxy, method, args) -> {
                    if (method.getName().equals("blit")) blits.incrementAndGet();
                    if (method.getName().equals("shaderRect") && args[5] instanceof PresenceBadgeProgram.Params badge && badge.thickness() > 0) ring.incrementAndGet();
                    return null;
                });
        var renderer = new PresenceIconElementRenderer(null);
        var layout = PresenceHudLayout.resolve(null, 320, 200);
        var snapshot = new PresencePartnerSnapshot(true, "owner", "partner", "test:icon", true, 2500, 1500, 1000);
        long now = 1000;
        for (var primary : new PresencePrimaryState[]{PresencePrimaryState.IDLE, PresencePrimaryState.LOADING,
                PresencePrimaryState.LISTENING, PresencePrimaryState.ERROR, PresencePrimaryState.THINKING,
                PresencePrimaryState.RECONNECTING, PresencePrimaryState.RESPONDING}) {
            boolean allowed = switch (primary) {
                case IDLE, LISTENING, THINKING, RESPONDING -> true;
                default -> false;
            };
            var display = new PresenceHudDisplay(true, "", primary, false, "");
            for (int step = 0; step < 2; step++, now += 330) {
                blits.set(0);
                ring.set(0);
                renderer.render(surface, new PresenceHudElementFrame("icon", PresenceHudElementType.ICON,
                        PresenceHudElementState.ACTIVE, display, new PresenceHudElementTiming(now, now, now),
                        PresenceHudVisualParameters.forState(display.visualState(), layout), snapshot));
                if (!allowed || step == 1) assertEquals(allowed, blits.get() > 0);
                if (!allowed || now >= snapshot.holdUntilMillis()) assertEquals(0, ring.get());
            }
        }
    }

    @Test
    void zeroStateEntryUsesTheFrameTimestampWithoutReadingAnotherClock() {
        PresenceHudElementTiming timing = new PresenceHudElementTiming(240L, 0L);

        assertEquals(240L, timing.updatedAtMillis());
        assertEquals(240L, timing.stateEnteredAtMillis());
    }

    @Test
    void negativeTimestampsAreClampedToTheRenderTimeDomain() {
        PresenceHudElementTiming timing = new PresenceHudElementTiming(-1L, -2L);

        assertEquals(0L, timing.updatedAtMillis());
        assertEquals(0L, timing.stateEnteredAtMillis());
    }
}
