package com.rheinmetal.tianshu.client.tool;

import com.rheinmetal.tianshu.api.entity.ActionWaits;
import com.rheinmetal.tianshu.api.entity.ItemHoldState;
import com.rheinmetal.tianshu.api.tool.CancellationSignal;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BodyOperationsTest {

    @AfterEach
    void clear() {
        BodyOperations.release("body-1");
    }

    @Test
    void aSecondLongOperationOnTheSameBodyIsBusy() {
        assertTrue(BodyOperations.acquire("body-1").isEmpty());
        ToolException refusal = BodyOperations.acquire("body-1").orElseThrow();
        assertEquals(ToolError.BUSY, refusal.code());
    }

    @Test
    void onlyAnAuthorizedObserverSeesTheOriginalActionUntilItAcknowledgesStop() {
        var unregister = TestBodies.register("body-1");
        var stop = new AtomicBoolean();
        var running = new CompletableFuture<String>();
        var read = new BodyActionTool();
        var args = new BodyActionTool.Args("body-1");
        var context = new ToolContext(ToolCaller.player("p", true), ToolSide.SERVER);
        var stranger = new ToolContext(ToolCaller.player("stranger", false), ToolSide.SERVER);
        try {
            var result = BodyOperations.guarded("body-1", stop::get, ActionWaits.MINE, () -> running);
            BodyOperations.progress("body-1", ActionWaits.MINE, 0.5);
            assertTrue(read.invoke(stranger, args).isCompletedExceptionally());
            var state = read.invoke(context, args).join();
            assertEquals(ItemHoldState.UNSUPPORTED, state.itemHold());
            assertEquals("entity.mine", state.operation().tool());
            assertEquals(ActionWaits.MINE.actionMillis(), state.operation().limitMillis());
            assertEquals(0.5, state.operation().progress());
            assertTrue(state.operation().cancelable());
            assertFalse(state.operation().stopRequested());
            stop.set(true);
            assertTrue(read.invoke(context, args).join().operation().stopRequested());
            assertFalse(result.isDone());
            running.complete("stopped");
            assertTrue(BodyOperations.current("body-1").isEmpty());
        } finally {
            unregister.run();
        }
    }

    @Test
    void aHoldOwnsItsSlotAcrossCallsAndOnlyItsOwnReleaseCanUnlockIt() {
        Runnable first = BodyOperations.reserveItemHold("body-1");
        assertEquals(BodyItemHoldTool.ID.name(), BodyOperations.current("body-1").orElseThrow().tool());
        assertEquals(ToolError.BUSY, BodyOperations.acquire("body-1").orElseThrow().code());
        first.run();
        Runnable next = BodyOperations.reserveItemHold("body-1");
        first.run();
        assertTrue(BodyOperations.current("body-1").isPresent());
        next.run();
        assertTrue(BodyOperations.current("body-1").isEmpty());
    }

    @Test
    void releasingLetsTheNextOperationStart() {
        assertTrue(BodyOperations.acquire("body-1").isEmpty());
        BodyOperations.release("body-1");
        assertTrue(BodyOperations.acquire("body-1").isEmpty());
    }

    @Test
    void guardedRunsOnceAndReleasesOnCompletion() {
        AtomicInteger runs = new AtomicInteger();
        CompletableFuture<String> result = BodyOperations.guarded("body-1", CancellationSignal.NEVER, () -> {
            runs.incrementAndGet();
            assertTrue(BodyOperations.acquire("body-1").isPresent(), "the slot is held while running");
            return CompletableFuture.completedFuture("done");
        });
        assertEquals("done", result.join());
        assertEquals(1, runs.get());
        assertTrue(BodyOperations.acquire("body-1").isEmpty(), "the slot was released");
    }

    @Test
    void cancellationBeforeDispatchDoesNotStartAnAction() {
        CompletableFuture<String> call = BodyOperations.guarded("body-1", () -> true, () -> {
            throw new AssertionError("a cancelled operation must not start");
        });
        CompletionException failure = assertThrows(CompletionException.class, call::join);
        assertEquals(ToolError.CANCELLED, ((ToolException) failure.getCause()).code());
        assertTrue(BodyOperations.acquire("body-1").isEmpty());
    }

    @Test
    void completionAllowsAnImmediateFollowUpOnTheSameBody() {
        CompletableFuture<String> action = new CompletableFuture<>();
        CompletableFuture<String> next = BodyOperations.guarded("body-1", CancellationSignal.NEVER, () -> action)
                .thenCompose(value -> BodyOperations.guarded("body-1", CancellationSignal.NEVER,
                        () -> CompletableFuture.completedFuture(value + " then picked up")));
        action.complete("mined");
        assertEquals("mined then picked up", next.join());
    }

    @Test
    void theBoundSignalIsWhatAdaptersPoll() {
        AtomicBoolean cancelled = new AtomicBoolean();
        CancellationSignal signal = cancelled::get;
        assertTrue(BodyOperations.acquire("body-1").isEmpty());
        BodyOperations.bindCancellation("body-1", signal);
        assertFalse(BodyOperations.cancelled("body-1"));
        cancelled.set(true);
        assertTrue(BodyOperations.cancelled("body-1"));
        BodyOperations.release("body-1");
        assertFalse(BodyOperations.cancelled("body-1"));
    }

    @Test
    void aSignalBoundWithoutTheSlotIsIgnored() {
        // Binding before a grant belongs to no operation; consulting it would let a dead call stop the next one.
        BodyOperations.bindCancellation("body-1", () -> true);

        assertFalse(BodyOperations.cancelled("body-1"));
    }

    @Test
    void aLateCompletionOfAReclaimedOperationDoesNotFreeTheNextSlot() {
        CompletableFuture<String> abandoned = new CompletableFuture<>();
        BodyOperations.guarded("body-1", CancellationSignal.NEVER, () -> abandoned);

        // The old operation's future was dropped, so its slot is reclaimed as stale and a new operation takes it.
        BodyOperations.release("body-1");
        assertTrue(BodyOperations.acquire("body-1").isEmpty());

        // The abandoned call now finally completes. Its release must not free the new generation's slot.
        abandoned.complete("done");

        assertTrue(BodyOperations.acquire("body-1").isPresent(),
                "a release from an older generation must not take the slot away from the current one");
    }

    @Test
    void aCallerTimeoutDoesNotPreventTheUnderlyingOperationFromReleasingItsSlot() {
        CompletableFuture<String> operation = new CompletableFuture<>();
        CompletableFuture<String> result = BodyOperations.guarded("body-1", CancellationSignal.NEVER,
                () -> operation);

        result.orTimeout(1, TimeUnit.MILLISECONDS).exceptionally(failure -> null).join();
        operation.complete("done");

        assertTrue(BodyOperations.acquire("body-1").isEmpty(),
                "completion of the underlying operation must release its slot after the caller timed out");
    }
}
