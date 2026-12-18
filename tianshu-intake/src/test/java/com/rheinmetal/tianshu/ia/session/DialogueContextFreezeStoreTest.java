package com.rheinmetal.tianshu.ia.session;

import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextFrame;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextSnapshot;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueInteractionHints;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextAvailability;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DialogueContextFreezeStoreTest {
    @Test
    void speechContextStaysAvailableForFinalText() {
        DialogueContextFreezeStore store = new DialogueContextFreezeStore();
        DialogueContextFrame frame = new DialogueContextFrame(
                new DialogueInteractionHints("create:wrench", true, false, false, 3.0D),
                new DialogueContextSnapshot("player", "minecraft:overworld", List.of(), List.of("mod:helmet"), Map.of())
        );

        store.observeContext(frame, 1_000L);
        store.freeze(42L, 2_000L, 2_000L);

        DialogueContextFrame restored = store.consume(42L).orElseThrow();

        assertEquals("create:wrench", restored.interactionHints().heldItemId());
        assertEquals(List.of("mod:helmet"), restored.contextSnapshot().equippedItemIds());
        assertTrue(store.consume(42L).isEmpty());
    }

    @Test
    void duplicateSpeechStartDoesNotReplaceTheFirstFrozenFrame() {
        DialogueContextFreezeStore store = new DialogueContextFreezeStore();
        DialogueContextFrame first = new DialogueContextFrame(
                new DialogueInteractionHints("mod:first", false, false, false, 0.0D),
                DialogueContextSnapshot.empty("player")
        );
        DialogueContextFrame duplicate = new DialogueContextFrame(
                new DialogueInteractionHints("mod:second", false, false, false, 0.0D),
                DialogueContextSnapshot.empty("player")
        );

        store.observeContext(first, 1_000L);
        store.observeContext(duplicate, 1_100L);
        store.freeze(42L, 1_050L, 1_050L);
        store.freeze(42L, 1_075L, 1_075L);

        assertEquals(first.interactionHints(), store.consume(42L).orElseThrow().interactionHints());
    }

    @Test
    void aDifferentSessionIdCannotConsumeAnotherTurnsFrame() {
        DialogueContextFreezeStore store = new DialogueContextFreezeStore();
        DialogueContextFrame frame = DialogueContextFrame.empty("player");
        store.observeContext(frame, 1_000L);
        store.freeze(42L, 1_100L, 1_100L);

        assertTrue(store.consume(43L).isEmpty());
        assertEquals(frame.interactionHints(), store.consume(42L).orElseThrow().interactionHints());
    }

    @Test
    void longSpeechKeepsItsFrozenContextUntilConsumed() {
        DialogueContextFreezeStore store = new DialogueContextFreezeStore();
        DialogueContextFrame frame = DialogueContextFrame.empty("player");
        store.observeContext(frame, 1_000L);
        store.freeze(42L, 1_100L, 1_100L);

        assertEquals(frame.interactionHints(), store.consume(42L).orElseThrow().interactionHints());
    }

    @Test
    void aFrozenTurnCountsAsActiveUntilItsFrameIsConsumed() {
        DialogueContextFreezeStore store = new DialogueContextFreezeStore();
        store.observeContext(DialogueContextFrame.empty("player"), 1_000L);
        store.freeze(42L, 1_100L, 1_100L);
        assertTrue(store.active().isPresent(), "a speaking turn pins the marker to its frame");

        assertTrue(store.consume(42L).isPresent());
        assertFalse(store.active().isPresent(),
                "arbitration consumed the frame; the marker may follow live context again");
    }

    @Test
    void anAbandonedTurnReleasesItsFrame() {
        DialogueContextFreezeStore store = new DialogueContextFreezeStore();
        store.freeze(42L, 1_000L, 1_000L);

        store.finish(42L, 2_000L);

        assertFalse(store.active().isPresent(),
                "an empty or failed recognition has no arbitration to consume the frame");
        assertTrue(store.consume(42L).isEmpty());
    }

    @Test
    void aLateStartCannotReopenAnEndedTurn() {
        DialogueContextFreezeStore store = new DialogueContextFreezeStore();
        store.finish(42L, 2_000L);
        store.freeze(42L, 1_000L, 1_000L);

        assertFalse(store.active().isPresent());
        assertTrue(store.consume(42L).isEmpty());
    }

    @Test
    void retainedFramesAreCappedSoAFailedTurnCannotGrowTheStoreForever() {
        DialogueContextFreezeStore store = new DialogueContextFreezeStore();
        for (long sessionId = 1L; sessionId <= 100L; sessionId++) {
            store.freeze(sessionId, 1_000L + sessionId, 1_000L + sessionId);
        }

        assertTrue(store.consume(1L).isEmpty(), "the oldest frame is evicted once the cap is reached");
        assertTrue(store.consume(100L).isPresent(), "the newest frame is still available");
    }

    @Test
    void aLateContextFrameCanCorrectTheFrozenFrameWhenItPredatesSpeech() {
        DialogueContextFreezeStore store = new DialogueContextFreezeStore();
        DialogueContextFrame early = frame("early");
        DialogueContextFrame latestBeforeSpeech = frame("latest");
        store.observeContext(early, 1_000L);
        store.freeze(42L, 3_000L, 3_000L);
        store.observeContext(latestBeforeSpeech, 2_000L);

        assertEquals("latest", store.consume(42L).orElseThrow().interactionHints().heldItemId());
    }

    @Test
    void aContextFrameCapturedAfterSpeechCannotRewriteItsFrozenFrame() {
        DialogueContextFreezeStore store = new DialogueContextFreezeStore();
        DialogueContextFrame before = frame("before");
        store.observeContext(before, 1_000L);
        store.freeze(42L, 2_000L, 2_000L);
        store.observeContext(frame("after"), 2_001L);

        assertEquals("before", store.consume(42L).orElseThrow().interactionHints().heldItemId());
    }

    @Test
    void monotonicTimesCanUseANegativeOrigin() {
        DialogueContextFreezeStore store = new DialogueContextFreezeStore();
        store.observeContext(frame("before"), -3_000L);
        store.freeze(42L, -2_000L, 2_000L);

        assertEquals("before", store.consume(42L).orElseThrow().interactionHints().heldItemId());
    }

    @Test
    void worldExitInvalidatesTurnsThatStartedBeforeIt() {
        DialogueContextFreezeStore store = new DialogueContextFreezeStore();
        store.observeContext(frame("before"), 1_000L);
        store.freeze(42L, 2_000L, 2_000L);
        store.observeContext(new DialogueContextFrame(
                DialogueInteractionHints.empty(),
                new DialogueContextSnapshot("player", "", List.of(), List.of(), Map.of(), null,
                        DialogueContextAvailability.WORLD_UNAVAILABLE, 3_000L, 0L, null)
        ), 3_000L);

        DialogueContextFrame frozen = store.consume(42L).orElseThrow();
        assertEquals(DialogueContextAvailability.WORLD_UNAVAILABLE, frozen.contextSnapshot().availability());
        assertEquals(2_000L, frozen.contextSnapshot().speechStartedAtMillis());
    }

    @Test
    void concurrentArbitrationsConsumeTheFrameOnlyOnce() throws Exception {
        DialogueContextFreezeStore store = new DialogueContextFreezeStore();
        store.freeze(42L, 1_000L, 1_000L);
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger consumed = new AtomicInteger();
        try {
            for (int index = 0; index < 2; index++) {
                executor.submit(() -> {
                    start.await();
                    if (store.consume(42L).isPresent()) {
                        consumed.incrementAndGet();
                    }
                    return null;
                });
            }
            start.countDown();
            executor.shutdown();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
            assertEquals(1, consumed.get());
        } finally {
            executor.shutdownNow();
        }
    }

    private static DialogueContextFrame frame(String heldItemId) {
        return new DialogueContextFrame(
                new DialogueInteractionHints(heldItemId, false, false, false, 0.0D),
                new DialogueContextSnapshot("player", "minecraft:overworld", List.of(), List.of(), Map.of(), null,
                        DialogueContextAvailability.AVAILABLE, 1_000L, 0L, null)
        );
    }
}
