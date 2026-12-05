package com.rheinmetal.tianshu.weaving;

/**
 * The interrupt one request raises to stop its own provider stream.
 *
 * <p>An inbound {@code CANCEL} has to reach the thread that is blocked on the HTTP exchange, and the
 * only mechanism the transport offers is {@link Thread#interrupt()}. That thread belongs to the host's
 * lane and is reused for the next envelope, so the flag it raises may not outlive the request: a
 * leftover interrupt would abort whichever request the lane hands the same thread next.</p>
 *
 * <p>Ownership is therefore tracked here instead of being assumed. Only an interrupt this instance
 * raised is cleared, and only while it is still pending; an interrupt that arrived from somewhere else
 * belongs to its own task and is left alone.</p>
 */
final class LlmCancelInterrupt {

    private boolean finished;
    private boolean raised;

    synchronized void raise(Thread worker) {
        if (!finished && !raised) {
            raised = true;
            worker.interrupt();
        }
    }

    /** Ends the cancellation window before committing the turn. */
    synchronized boolean finish() {
        finished = true;
        return !raised;
    }

    /** Runs on the lane worker. Late callbacks must observe the closed window. */
    synchronized void clearIfRaised() {
        finished = true;
        if (raised) {
            Thread.interrupted();
            raised = false;
        }
    }
}
