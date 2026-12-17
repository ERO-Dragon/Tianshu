package com.rheinmetal.tianshu.echo.runtime;

import com.rheinmetal.tianshu.protocol.Priority;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsSessionManagerTest {
    /**
     * A session is created per sentence and carries the whole text, so keeping terminal ones made this the one
     * structure that grew for as long as the player kept talking.
     */
    @Test
    void terminalSessionsDoNotStayInTheManager() {
        TtsSessionManager manager = new TtsSessionManager();
        TtsSession completed = manager.create(request("completed"));
        TtsSession cancelled = manager.create(request("cancelled"));
        TtsSession live = manager.create(request("live"));

        manager.complete(completed);
        manager.cancel("cancelled", "stop");

        assertEquals(1, manager.liveCount(), "only the session that can still change may remain");
        assertFalse(manager.cancel("cancelled", "stop again").isPresent(),
                "a cancelled session has nothing left to stop");
        manager.complete(live);
        assertEquals(0, manager.liveCount());
    }

    @Test
    void cancelAllCancelsOnlyNonTerminalSessions() {
        TtsSessionManager manager = new TtsSessionManager();
        TtsSession queued = manager.create(request("queued"));
        TtsSession playing = manager.create(request("playing"));
        TtsSession completed = manager.create(request("completed"));
        queued.transition(TtsSessionState.QUEUED);
        playing.transition(TtsSessionState.PLAYING);
        completed.complete();
        manager.activate(playing);

        List<TtsSession> cancelled = manager.cancelAll("stop all");

        assertEquals(2, cancelled.size());
        assertEquals(TtsSessionState.CANCELLED, queued.state());
        assertEquals(TtsSessionState.CANCELLED, playing.state());
        assertEquals(TtsSessionState.COMPLETED, completed.state());
        assertFalse(manager.active().isPresent());
    }

    @Test
    void cancelDoesNotChangeTerminalSession() {
        TtsSessionManager manager = new TtsSessionManager();
        TtsSession session = manager.create(request("request-1"));
        session.complete();

        assertFalse(manager.cancel("request-1", "stop").isPresent());
        assertEquals(TtsSessionState.COMPLETED, session.state());
        assertEquals(0, manager.liveCount(), "a terminal session must leave the manager even if it changed externally");
    }

    @Test
    void managerRetiresSessionsThatBecameTerminalOutsideTheManager() {
        TtsSessionManager manager = new TtsSessionManager();
        TtsSession completed = manager.create(request("completed"));
        TtsSession failed = manager.create(request("failed"));
        completed.complete();
        failed.fail(TtsFailure.of(TtsFailureCode.SYNTHESIS_FAILED, "failed"));

        assertFalse(manager.completeIfTracked(completed));
        manager.fail(failed, TtsFailure.of(TtsFailureCode.SYNTHESIS_FAILED, "late failure"));

        assertEquals(0, manager.liveCount());
    }

    @Test
    void activateIgnoresTerminalSession() {
        TtsSessionManager manager = new TtsSessionManager();
        TtsSession session = manager.create(request("request-1"));
        session.cancel("stop");

        manager.activate(session);

        assertFalse(manager.active().isPresent());
    }

    @Test
    void staleSessionCannotCompleteOrFailAfterItLeavesTheManager() {
        TtsSessionManager manager = new TtsSessionManager();
        TtsSession stale = manager.create(request("request-1"));
        manager.clear();

        assertFalse(manager.completeIfTracked(stale));
        assertFalse(manager.failIfTracked(stale, TtsFailure.of(TtsFailureCode.SYNTHESIS_FAILED, "late failure")));
        assertEquals(TtsSessionState.CREATED, stale.state());
        assertEquals(0, manager.liveCount());
    }

    @Test
    void sessionsWithTheSameRequestIdHaveIndependentLifecycles() {
        TtsSessionManager manager = new TtsSessionManager();
        TtsRequest sharedRequest = request("shared");
        TtsSession first = manager.create(sharedRequest);
        TtsSession second = manager.create(sharedRequest);

        assertEquals(2, manager.liveCount());
        assertTrue(manager.completeIfTracked(first));
        assertTrue(manager.failIfTracked(second,
                TtsFailure.of(TtsFailureCode.SYNTHESIS_FAILED, "second sentence failed")));
        assertEquals(TtsSessionState.COMPLETED, first.state());
        assertEquals(TtsSessionState.FAILED, second.state());
        assertEquals(0, manager.liveCount());
    }

    @Test
    void cancellingOneSessionDoesNotCancelAnotherWithTheSameRequestId() {
        TtsSessionManager manager = new TtsSessionManager();
        TtsRequest sharedRequest = request("shared");
        TtsSession first = manager.create(sharedRequest);
        TtsSession second = manager.create(sharedRequest);

        assertTrue(manager.cancel(first, "stop first sentence").isPresent());

        assertEquals(TtsSessionState.CANCELLED, first.state());
        assertFalse(second.isTerminal());
        assertEquals(1, manager.liveCount());
        assertTrue(manager.completeIfTracked(second));
        assertEquals(0, manager.liveCount());
    }

    private static TtsRequest request(String requestId) {
        return new TtsRequest(
                requestId,
                requestId,
                requestId,
                requestId,
                "hello",
                TtsRequestSource.of("module.dubhe"),
                TtsPlaybackPolicy.QUEUE,
                Priority.NORMAL,
                TtsVoiceProfile.defaults()
        );
    }
}
