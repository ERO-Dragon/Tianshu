package com.rheinmetal.tianshu.presence;

import com.rheinmetal.tianshu.presence.model.PresenceActivitySnapshot;
import com.rheinmetal.tianshu.presence.model.PresencePrimaryState;
import com.rheinmetal.tianshu.presence.status.PresenceActivityTracker;
import com.rheinmetal.tianshu.presence.payload.PresenceActivityAction;
import com.rheinmetal.tianshu.presence.payload.PresenceActivityPayload;
import com.rheinmetal.tianshu.presence.payload.PresenceActivityType;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PresenceActivityTrackerTest {
    @Test
    void listeningIsAPrimaryStateWhileTheTurnRuns() {
        AtomicLong now = new AtomicLong(1_000L);
        PresenceActivityTracker tracker = new PresenceActivityTracker(now::get);
        tracker.startWorldSession();

        tracker.accept("module.intake", started("asr.speech.7", PresenceActivityType.LISTENING, now.get(), 8_000L));

        PresenceActivitySnapshot listening = tracker.snapshot();
        assertEquals(PresencePrimaryState.LISTENING, listening.primaryState());
        assertFalse(listening.backgroundTask());

        tracker.accept("module.intake", ended("asr.speech.7", PresenceActivityType.LISTENING, now.get()));

        assertEquals(PresencePrimaryState.IDLE, tracker.snapshot().primaryState());
    }

    @Test
    void listeningOwnsThePrimarySlotUntilTheTurnIsResolved() {
        AtomicLong now = new AtomicLong(1_200L);
        PresenceActivityTracker tracker = new PresenceActivityTracker(now::get);
        tracker.startWorldSession();

        tracker.accept("module.intake", started("asr.speech.7", PresenceActivityType.LISTENING, now.get(), 30_000L));
        tracker.accept("module.weaving", started("llm.model.load", PresenceActivityType.LOADING, now.get(), 30_000L));

        assertEquals(PresencePrimaryState.LISTENING, tracker.snapshot().primaryState(),
                "a live speech turn outranks an ambient load");

        tracker.accept("module.dubhe", started("dubhe.chat.1", PresenceActivityType.THINKING, now.get(), 30_000L));

        assertEquals(PresencePrimaryState.LISTENING, tracker.snapshot().primaryState(),
                "the speech turn owns the slot until the arbiter resolves it");

        tracker.accept("module.intake", ended("asr.speech.7", PresenceActivityType.LISTENING, now.get()));

        assertEquals(PresencePrimaryState.THINKING, tracker.snapshot().primaryState(),
                "ending the turn hands the slot to the conversation that follows it");
    }

    @Test
    void theTurnResolverMayCloseTheListeningStateItDidNotOpen() {
        AtomicLong now = new AtomicLong(1_500L);
        PresenceActivityTracker tracker = new PresenceActivityTracker(now::get);
        tracker.startWorldSession();
        tracker.accept("module.intake", started("asr.speech.7", PresenceActivityType.LISTENING, now.get(), 120_000L));

        tracker.accept("module.ia", ended("asr.speech.7", PresenceActivityType.LISTENING, now.get()));

        assertEquals(PresencePrimaryState.IDLE, tracker.snapshot().primaryState(),
                "the arbiter resolves the turn, so it closes the state the speech module opened");
    }

    @Test
    void aTurnScopedStateCannotBeOpenedByAnotherModule() {
        AtomicLong now = new AtomicLong(1_600L);
        PresenceActivityTracker tracker = new PresenceActivityTracker(now::get);
        tracker.startWorldSession();

        tracker.accept("module.ia", started("asr.speech.7", PresenceActivityType.LISTENING, now.get(), 30_000L));

        assertEquals(PresencePrimaryState.IDLE, tracker.snapshot().primaryState(),
                "only the speech module may open the state");
    }

    @Test
    void backgroundTaskRunsNextToThePrimaryStateInsteadOfCompeting() {
        AtomicLong now = new AtomicLong(2_000L);
        PresenceActivityTracker tracker = new PresenceActivityTracker(now::get);
        tracker.startWorldSession();

        tracker.accept("module.weaving", started("llm.model.load", PresenceActivityType.LOADING, now.get(), 30_000L));
        tracker.accept("module.dubhe", started("dubhe.memory.maintenance", PresenceActivityType.PROCESSING_TASK, now.get(), 30_000L));

        PresenceActivitySnapshot loading = tracker.snapshot();
        assertEquals(PresencePrimaryState.LOADING, loading.primaryState());
        assertTrue(loading.backgroundTask());

        tracker.accept("module.weaving", ended("llm.model.load", PresenceActivityType.LOADING, now.get()));

        PresenceActivitySnapshot idle = tracker.snapshot();
        assertEquals(PresencePrimaryState.IDLE, idle.primaryState());
        assertTrue(idle.backgroundTask(), "the background task keeps running after the load finished");
    }

    @Test
    void primaryStateUsesProductPriorityWithoutCancellingLowerActivities() {
        AtomicLong now = new AtomicLong(3_000L);
        PresenceActivityTracker tracker = new PresenceActivityTracker(now::get);
        tracker.startWorldSession();

        tracker.accept("module.weaving", started("llm.model.load", PresenceActivityType.LOADING, now.get(), 30_000L));
        tracker.accept("module.dubhe", started("dubhe.chat.1", PresenceActivityType.THINKING, now.get(), 30_000L));
        tracker.accept("module.dubhe", started("dubhe.chat.1", PresenceActivityType.RESPONDING, now.get(), 30_000L));

        assertEquals(PresencePrimaryState.RESPONDING, tracker.snapshot().primaryState());

        tracker.accept("module.dubhe", ended("dubhe.chat.1", PresenceActivityType.RESPONDING, now.get()));
        assertEquals(PresencePrimaryState.THINKING, tracker.snapshot().primaryState());

        tracker.accept("module.dubhe", ended("dubhe.chat.1", PresenceActivityType.THINKING, now.get()));
        assertEquals(PresencePrimaryState.LOADING, tracker.snapshot().primaryState());
    }

    @Test
    void anErrorDoesNotInterruptAConversationThatIsStillRunning() {
        AtomicLong now = new AtomicLong(3_500L);
        PresenceActivityTracker tracker = new PresenceActivityTracker(now::get);
        tracker.startWorldSession();

        tracker.accept("module.dubhe", started("dubhe.chat.1", PresenceActivityType.THINKING, now.get(), 30_000L));
        tracker.accept("module.weaving", started("llm.runtime.error", PresenceActivityType.ERROR, now.get(), 12_000L));

        assertEquals(PresencePrimaryState.THINKING, tracker.snapshot().primaryState(),
                "a failure from another module never hides the turn the player is in");

        tracker.accept("module.dubhe", ended("dubhe.chat.1", PresenceActivityType.THINKING, now.get()));

        assertEquals(PresencePrimaryState.ERROR, tracker.snapshot().primaryState(),
                "once the turn ends, the failure is what the player has to see");
    }

    @Test
    void errorAndReconnectingAreOpenToEveryModule() {
        AtomicLong now = new AtomicLong(3_800L);
        PresenceActivityTracker tracker = new PresenceActivityTracker(now::get);
        tracker.startWorldSession();

        tracker.accept("external.mod", started("external.error", PresenceActivityType.ERROR, now.get(), 5_000L));
        assertEquals(PresencePrimaryState.ERROR, tracker.snapshot().primaryState());

        tracker.accept("external.mod", ended("external.error", PresenceActivityType.ERROR, now.get()));
        tracker.accept("external.mod", started("external.retry", PresenceActivityType.RECONNECTING, now.get(), 5_000L));
        assertEquals(PresencePrimaryState.RECONNECTING, tracker.snapshot().primaryState());
    }

    @Test
    void conversationPartnersOwnTheirPhasesEvenWhenTurnIdsMatch() {
        AtomicLong now = new AtomicLong(4_000L);
        PresenceActivityTracker tracker = new PresenceActivityTracker(now::get);
        tracker.startWorldSession();

        tracker.accept("external.mod", started("turn.7", PresenceActivityType.THINKING, now.get(), 30_000L));
        assertEquals(PresencePrimaryState.THINKING, tracker.snapshot().primaryState());
        assertEquals("external.mod", tracker.snapshot().primarySourceId());

        tracker.accept("module.dubhe", started("turn.7", PresenceActivityType.THINKING, now.incrementAndGet(), 30_000L));
        tracker.accept("external.mod", ended("turn.7", PresenceActivityType.THINKING, now.get()));
        tracker.accept("external.mod", started("turn.7", PresenceActivityType.RESPONDING, now.get(), 30_000L));
        tracker.accept("module.dubhe", ended("turn.7", PresenceActivityType.RESPONDING, now.get()));
        assertEquals(PresencePrimaryState.RESPONDING, tracker.snapshot().primaryState());
        assertEquals("external.mod", tracker.snapshot().primarySourceId());

        tracker.accept("external.mod", ended("turn.7", PresenceActivityType.RESPONDING, now.get()));
        assertEquals(PresencePrimaryState.THINKING, tracker.snapshot().primaryState());
        assertEquals("module.dubhe", tracker.snapshot().primarySourceId());
    }

    @Test
    void concurrentBackgroundTasksEndIndependentlyAndExpireAsFallback() {
        AtomicLong now = new AtomicLong(5_000L);
        PresenceActivityTracker tracker = new PresenceActivityTracker(now::get);
        tracker.startWorldSession();

        tracker.accept("module.dubhe", started("task.a", PresenceActivityType.PROCESSING_TASK, now.get(), 500L));
        tracker.accept("module.dubhe", started("task.b", PresenceActivityType.PROCESSING_TASK, now.get(), 2_000L));
        tracker.accept("module.dubhe", ended("task.a", PresenceActivityType.PROCESSING_TASK, now.get()));

        assertEquals(PresencePrimaryState.IDLE, tracker.snapshot().primaryState());
        assertTrue(tracker.snapshot().backgroundTask());

        now.set(7_001L);
        PresenceActivitySnapshot expired = tracker.snapshot();
        assertEquals(PresencePrimaryState.IDLE, expired.primaryState());
        assertFalse(expired.backgroundTask());
    }

    @Test
    void worldRestartRejectsEventsCreatedBeforeTheNewSession() {
        AtomicLong now = new AtomicLong(10_000L);
        PresenceActivityTracker tracker = new PresenceActivityTracker(now::get);
        tracker.startWorldSession();
        tracker.accept("module.dubhe", started("old.task", PresenceActivityType.PROCESSING_TASK, now.get(), 30_000L));

        tracker.stopWorldSession();
        now.set(20_000L);
        tracker.startWorldSession();
        tracker.accept("module.dubhe", started("late.old.task", PresenceActivityType.PROCESSING_TASK, 15_000L, 30_000L));

        assertEquals(PresencePrimaryState.IDLE, tracker.snapshot().primaryState());
        assertFalse(tracker.snapshot().backgroundTask());
    }

    @Test
    void unchangedSnapshotsAreCachedUntilAnActivityChangesOrExpires() {
        AtomicLong now = new AtomicLong(30_000L);
        PresenceActivityTracker tracker = new PresenceActivityTracker(now::get);
        tracker.startWorldSession();
        tracker.accept("module.dubhe", started("dubhe.chat.1", PresenceActivityType.THINKING, now.get(), 5_000L));

        PresenceActivitySnapshot first = tracker.snapshot();
        now.set(31_000L);
        PresenceActivitySnapshot unchanged = tracker.snapshot();

        assertTrue(first == unchanged);

        now.set(35_001L);
        PresenceActivitySnapshot expired = tracker.snapshot();
        assertFalse(expired == unchanged);
        assertEquals(PresencePrimaryState.IDLE, expired.primaryState());
    }

    @Test
    void aLateEndCannotCloseTheNextUseOfTheSameId() {
        AtomicLong now = new AtomicLong(1000);
        var tracker = new PresenceActivityTracker(now::get);
        tracker.startWorldSession();
        now.set(2000);
        tracker.accept("module.weaving", started("load", PresenceActivityType.LOADING, now.get(), 5000));
        tracker.accept("module.weaving", ended("load", PresenceActivityType.LOADING, 1500));
        assertEquals(PresencePrimaryState.LOADING, tracker.snapshot().primaryState());
    }

    /**
     * Intake publishes speech as {@code module.intake}, so the reservation must name that identity.
     *
     * <p>The two ids agreed by accident while both were {@code module.asr}: intake renamed first and the HUD stayed
     * idle for every turn, while these tests stayed green because they spoke the old name. Asserting the rule against
     * the identity the publisher actually uses makes the next rename fail here instead of in game.</p>
     */
    @Test
    void listeningIsReservedForTheIdentityTheSpeechModuleActuallyPublishes() {
        assertEquals("module.intake", PresenceActivityType.LISTENING.publisherModuleId());
    }

    /**
     * Echo publishes its model load as {@code module.echo}; loading is open to every module, so the rename costs it
     * nothing. This pins that: the reservation above is the only place presence names a module.
     */
    @Test
    void anyModuleMayReportLoadingIncludingTheRenamedEcho() {
        AtomicLong now = new AtomicLong(2_000L);
        PresenceActivityTracker tracker = new PresenceActivityTracker(now::get);
        tracker.startWorldSession();

        tracker.accept("module.echo", started("tts.model.load", PresenceActivityType.LOADING, now.get(), 30_000L));

        assertEquals(PresencePrimaryState.LOADING, tracker.snapshot().primaryState());
    }

    private static PresenceActivityPayload started(
            String id,
            PresenceActivityType type,
            long occurredAtMillis,
            long ttlMillis
    ) {
        return new PresenceActivityPayload(id, type, PresenceActivityAction.STARTED, occurredAtMillis, ttlMillis);
    }

    private static PresenceActivityPayload ended(String id, PresenceActivityType type, long occurredAtMillis) {
        return new PresenceActivityPayload(id, type, PresenceActivityAction.ENDED, occurredAtMillis, 0L);
    }
}
