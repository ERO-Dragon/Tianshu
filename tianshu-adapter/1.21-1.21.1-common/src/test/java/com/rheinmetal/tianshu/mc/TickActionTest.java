package com.rheinmetal.tianshu.mc;

import com.rheinmetal.tianshu.mc.host.ServerTicks;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

class TickActionTest {

    @Test
    void throwingTickReleasesBeforeNotifyingCaller() {
        var events = new ArrayList<String>();
        var failure = new IllegalStateException("failed step");
        var future = TickAction.start(Runnable::run, "walk", action -> {
            action.onClose(() -> events.add("released"));
            action.next(ServerTicks.INSTANCE, () -> { throw failure; });
        });
        future.whenComplete((value, thrown) -> events.add("notified"));
        ServerTicks.INSTANCE.fire();
        assertSame(failure, assertThrows(CompletionException.class, future::join).getCause());
        assertEquals(List.of("released", "notified"), events);
    }

    @Test
    void stoppingTheServerClosesPendingWorkOnce() {
        var events = new ArrayList<String>();
        var future = TickAction.start(Runnable::run, "mine", action -> {
            action.onClose(() -> events.add("closed"));
            action.next(ServerTicks.INSTANCE, () -> events.add("ran"));
        });
        ServerTicks.INSTANCE.clear();
        ServerTicks.INSTANCE.fire();
        assertTrue(future.isCancelled());
        assertEquals(List.of("closed"), events);
    }
}
