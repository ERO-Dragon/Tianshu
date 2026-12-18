package com.rheinmetal.tianshu.presence.context;

import com.rheinmetal.tianshu.client.host.game.GameInteractionContext;
import com.rheinmetal.tianshu.client.host.game.GameScreenKind;
import com.rheinmetal.tianshu.client.host.game.GameTarget;
import com.rheinmetal.tianshu.presence.FakeGameContextPort;
import com.rheinmetal.tianshu.presence.model.PresenceContextAvailability;
import com.rheinmetal.tianshu.presence.payload.PresenceInteractionContextPayload;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PresenceInteractionContextWatcherTest {
    private final List<PresenceInteractionContextPayload> published = new ArrayList<>();
    private final FakeGameContextPort port = new FakeGameContextPort();

    @Test
    void publishesTheFirstCaptureAndNothingWhileTheInteractionStaysTheSame() {
        port.interaction(() -> interaction("minecraft:stick", "touhou_little_maid:maid"));
        PresenceInteractionContextWatcher watcher = new PresenceInteractionContextWatcher(port);
        watcher.setSink(published::add);

        watcher.poll();
        watcher.poll();

        assertEquals(1, published.size());
        PresenceInteractionContextPayload payload = published.get(0);
        assertEquals("player", payload.playerId());
        assertEquals("minecraft:stick", payload.heldItemId());
        assertEquals("touhou_little_maid:maid", payload.crosshairEntityTypeId());
        assertTrue(payload.crosshairHit());
        assertEquals(List.of("minecraft:iron_helmet"), payload.equippedItemIds());
        assertEquals(List.of("interaction", "blockTarget", "interaction", "blockTarget"), port.captures(),
                "the per-tick path reads only the interaction slice and current block target");
    }

    @Test
    void publishesAgainWhenTheHeldItemChanges() {
        String[] held = {"minecraft:stick"};
        port.interaction(() -> interaction(held[0], ""));
        PresenceInteractionContextWatcher watcher = new PresenceInteractionContextWatcher(port);
        watcher.setSink(published::add);

        watcher.poll();
        held[0] = "minecraft:apple";
        watcher.poll();

        assertEquals(2, published.size());
        assertEquals("minecraft:apple", published.get(1).heldItemId());
        assertFalse(published.get(1).crosshairHit());
    }

    @Test
    void aFailingCapturePreservesTheLastValidSampleAndPublishesFailureOnce() {
        port.interaction(() -> interaction("minecraft:stick", "touhou_little_maid:maid"));
        PresenceInteractionContextWatcher watcher = new PresenceInteractionContextWatcher(port);
        watcher.setSink(published::add);

        watcher.poll();
        long sampledAtMillis = published.get(0).occurredAtMillis();
        port.failWith(new IllegalStateException("broken capture"));
        watcher.poll();
        watcher.poll();

        assertEquals(2, published.size());
        PresenceInteractionContextPayload failed = published.get(1);
        assertEquals(PresenceContextAvailability.CAPTURE_FAILED, failed.availability());
        assertTrue(failed.worldAvailable());
        assertEquals(sampledAtMillis, failed.occurredAtMillis());
        assertEquals("touhou_little_maid:maid", failed.crosshairEntityTypeId());

        port.failWith(null);
        watcher.poll();

        assertEquals(3, published.size());
        assertEquals(PresenceContextAvailability.AVAILABLE, published.get(2).availability());
    }

    @Test
    void aFirstCaptureFailureDoesNotClaimAWorldWhenThePlayerIsUnknown() {
        port.playerId("").failWith(new IllegalStateException("broken capture"));
        PresenceInteractionContextWatcher watcher = new PresenceInteractionContextWatcher(port);
        watcher.setSink(published::add);

        watcher.poll();

        assertEquals(1, published.size());
        assertEquals(PresenceContextAvailability.CAPTURE_FAILED, published.get(0).availability());
        assertFalse(published.get(0).worldAvailable());
    }

    @Test
    void publishesWorldUnavailableOnceOutsideAWorld() {
        port.playerId("").interaction(() -> interaction("minecraft:stick", ""));
        PresenceInteractionContextWatcher watcher = new PresenceInteractionContextWatcher(port);
        watcher.setSink(published::add);

        watcher.poll();
        watcher.poll();

        assertEquals(1, published.size());
        assertEquals(PresenceContextAvailability.WORLD_UNAVAILABLE, published.get(0).availability());
        assertFalse(published.get(0).worldAvailable());
        assertFalse(published.get(0).crosshairHit());
    }

    @Test
    void stoppingAWorldSessionPublishesAnUnavailableBoundaryAndDropsOldValues() {
        port.interaction(() -> interaction("minecraft:stick", "touhou_little_maid:maid"));
        PresenceInteractionContextWatcher watcher = new PresenceInteractionContextWatcher(port);
        watcher.setSink(published::add);

        watcher.poll();
        watcher.stopWorldSession();
        watcher.stopWorldSession();
        watcher.poll();

        assertEquals(2, published.size());
        PresenceInteractionContextPayload unavailable = published.get(1);
        assertEquals(PresenceContextAvailability.WORLD_UNAVAILABLE, unavailable.availability());
        assertFalse(unavailable.worldAvailable());
        assertFalse(unavailable.crosshairHit());
        assertEquals("", unavailable.crosshairEntityId());
    }

    @Test
    void resetMakesTheNextCapturePublishAgain() {
        port.interaction(() -> interaction("minecraft:stick", ""));
        PresenceInteractionContextWatcher watcher = new PresenceInteractionContextWatcher(port);
        watcher.setSink(published::add);

        watcher.poll();
        watcher.reset();
        watcher.poll();

        assertEquals(2, published.size());
    }

    private static GameInteractionContext interaction(String heldItemId, String crosshairEntityTypeId) {
        GameTarget target = crosshairEntityTypeId.isBlank()
                ? GameTarget.EMPTY
                : new GameTarget("entity-1", crosshairEntityTypeId, "酒狐", 2.0D, true);
        return new GameInteractionContext(
                "minecraft:overworld",
                "",
                GameScreenKind.NONE,
                heldItemId,
                "",
                List.of("minecraft:iron_helmet"),
                target,
                false,
                false,
                false,
                1_000L
        );
    }
}
