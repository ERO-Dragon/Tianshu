package com.rheinmetal.tianshu.mc;

import com.rheinmetal.tianshu.api.entity.ActionWaits;
import com.rheinmetal.tianshu.mc.host.ServerTicks;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class TickActionTest {

    @Test
    void throwingTickReleasesBeforeNotifyingCaller() {
        var events = new ArrayList<String>();
        var failure = new IllegalStateException("failed step");
        var ticks = new ServerTicks();
        var action = new TickAction<Void>(ActionWaits.MOVE);
        var future = action.start(Runnable::run, () -> {
            action.onClose(() -> events.add("released"));
            action.next(ticks, () -> { throw failure; });
        });
        future.whenComplete((value, thrown) -> events.add("notified"));
        ticks.fire();
        assertSame(failure, assertThrows(CompletionException.class, future::join).getCause());
        assertEquals(List.of("released", "notified"), events);
    }

    @Test
    void stoppingTheServerClosesPendingWorkOnce() {
        var events = new ArrayList<String>();
        var ticks = new ServerTicks();
        var action = new TickAction<Void>(ActionWaits.MINE);
        var future = action.start(Runnable::run, () -> {
            action.onClose(() -> events.add("closed"));
            action.next(ticks, () -> events.add("ran"));
        });
        ticks.close();
        ticks.fire();
        assertTrue(future.isCancelled());
        assertEquals(List.of("closed"), events);
    }

    @Test
    void elapsedTimeIncludesQueueingEvenWhenNoTickHasRun() {
        var clock = new AtomicLong();
        var action = new TickAction<Boolean>(ActionWaits.MINE, clock::get);
        var queue = new ArrayList<Runnable>();
        var future = action.start(queue::add, () -> action.complete(action.pastDeadline()));
        clock.set(TimeUnit.MILLISECONDS.toNanos(ActionWaits.MINE.actionMillis()) + 1);
        queue.get(0).run();
        assertTrue(future.join());
        assertEquals(0, action.elapsedTicks());
        assertFalse(action.lastTick());
    }

    @Test
    void finalTickCanStillSettleAtTheDeadline() {
        var clock = new AtomicLong();
        var action = new TickAction<Integer>(ActionWaits.MINE, clock::get);
        var ticks = new ServerTicks();
        Runnable step = new Runnable() {
            @Override
            public void run() {
                if (action.lastTick() || action.pastDeadline()) {
                    action.complete(action.elapsedTicks());
                } else {
                    action.next(ticks, this);
                }
            }
        };
        var future = action.start(Runnable::run, () -> action.next(ticks, step));
        for (int i = 1; i <= ActionWaits.MINE.actionTicks(); i++) {
            assertFalse(future.isDone());
            clock.set(TimeUnit.MILLISECONDS.toNanos(50L * i));
            ticks.fire();
        }
        assertTrue(future.isDone());
        assertEquals(ActionWaits.MINE.actionTicks(), future.join());
        assertFalse(action.pastDeadline());
    }

    @Test
    void replacingAnotherPendingTaskDoesNotConsumeTwoStepsInOneTick() {
        var ticks = new ServerTicks();
        var events = new ArrayList<String>();
        var cancellation = new AtomicReference<Runnable>();
        ticks.onNextTick(() -> {
            events.add("first");
            cancellation.get().run();
            ticks.onNextTick(() -> events.add("next"));
        });
        cancellation.set(ticks.onNextTick(() -> events.add("cancelled")));
        ticks.fire();
        assertEquals(List.of("first"), events);
        ticks.fire();
        assertEquals(List.of("first", "next"), events);
    }

    @Test
    void aClosedSessionCannotRunLateWorkInANewSession() {
        var oldSession = new ServerTicks();
        var newSession = new ServerTicks();
        var events = new ArrayList<String>();
        var oldAction = new TickAction<Void>(ActionWaits.MINE);
        var oldFuture = oldAction.start(Runnable::run, () -> oldAction.next(oldSession,
                () -> events.add("old action ran")));

        oldSession.close();
        oldSession.onNextTick(new ServerTicks.PendingAction() {
            @Override
            public void run() {
                events.add("late action ran");
            }

            @Override
            public void serverStopped() {
                events.add("late action stopped");
            }
        });
        newSession.onNextTick(() -> events.add("new action ran"));
        newSession.fire();

        assertTrue(oldFuture.isCancelled());
        assertEquals(List.of("late action stopped", "new action ran"), events);
    }

    @Test
    void cancellingAnOldQueueHandleCannotRemoveWorkFromANewSession() {
        var oldSession = new ServerTicks();
        var newSession = new ServerTicks();
        var events = new ArrayList<String>();
        Runnable oldCancellation = oldSession.onNextTick(() -> events.add("old action ran"));
        newSession.onNextTick(() -> events.add("new action ran"));

        oldSession.close();
        oldCancellation.run();
        newSession.fire();

        assertEquals(List.of("new action ran"), events);
    }

    @Test
    void mapsTheResultAfterCleanup() {
        var action = new TickAction<String>(ActionWaits.MOVE);
        List<String> order = new ArrayList<>();

        var result = action.start(Runnable::run, () -> {
            action.onClose(() -> order.add("cleanup"));
            action.mapResult(value -> {
                order.add("map");
                return value + " reported";
            });
            action.complete("finished");
        });

        assertEquals("finished reported", result.join());
        assertEquals(List.of("cleanup", "map"), order);
    }
}
