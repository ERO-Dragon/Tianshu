package com.rheinmetal.tianshu.lab.acceptance;

import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.game.ActorStatusPort;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.client.host.ClientScheduler;
import com.rheinmetal.tianshu.client.host.game.ClientGameContextPort;
import com.rheinmetal.tianshu.lab.LabHostTrace;
import com.rheinmetal.tianshu.lab.LabModuleRegistration;
import com.rheinmetal.tianshu.protocol.runtime.ModuleRuntimeAccess;

import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The live handles a case needs but that only the module runtime can supply.
 *
 * <p>Cases are static utilities over the platform's registries; most need nothing else. The ones that exercise module
 * execution or read the game do — and reaching them by scanning internals would be a second, invented path beside the
 * real one. The bench therefore receives the same {@link ModuleRuntimeAccess} and {@link ClientGameContextPort} the
 * module itself was assembled with, and skips those cases when they are absent (a bare JVM has neither).</p>
 *
 * <p>{@link LabHostTrace} is the same rule for the host: what happened to this module is not in any registry the bench
 * may read, so the module hands its own record over.</p>
 */
public final class AcceptanceEnvironment {

    /**
     * How long the bench waits for the game thread to pick a task up.
     *
     * <p>This is a queueing budget, not a work budget: five seconds measured a whole client hoping for a tick while the
     * machine was also building, and a server thread that had not run yet cannot be told apart from one that hung. The
     * cost of being generous is that a real hang is reported later; the cost of being tight was a suite that failed on
     * whichever tool happened to be dispatched at the wrong moment.</p>
     */
    private static final long THREAD_DISPATCH_TIMEOUT_SECONDS = 20L;
    private static volatile Binding binding = new Binding(null, null, null, null);

    static final class ActorNotSettledException extends IllegalStateException {
        ActorNotSettledException(String actorId) {
            super("fixture actor did not settle on the ground: " + actorId);
        }
    }

    private AcceptanceEnvironment() {
    }

    public static void install(ModuleRuntimeAccess access, ClientGameContextPort context,
                               ClientScheduler clientScheduler, LabHostTrace host) {
        binding = new Binding(access, context, clientScheduler, host);
    }

    public static void clear() {
        binding = new Binding(null, null, null, null);
    }

    /** @return the module runtime, or {@code null} when this bench runs without one */
    public static ModuleRuntimeAccess runtime() {
        return binding.runtime();
    }

    /** @return the game's read-only context, or {@code null} when this bench runs without a client */
    public static ClientGameContextPort gameContext() {
        return binding.gameContext();
    }

    /** @return this module's own record of its life in the host, or {@code null} when the bench runs standalone */
    public static LabHostTrace host() {
        return binding.host();
    }

    /** Runs a live game read on the client thread while keeping the acceptance suite on its worker. */
    public static <T> T readGame(Function<ClientGameContextPort, T> read) {
        Binding current = binding;
        ClientGameContextPort context = current.gameContext();
        if (context == null) {
            return null;
        }
        ClientScheduler clientScheduler = current.scheduler();
        if (clientScheduler == null) {
            throw new IllegalStateException("client scheduler is unavailable");
        }
        try {
            return clientScheduler.supply(() -> read.apply(context))
                    .get(THREAD_DISPATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for a game-thread read", interrupted);
        } catch (java.util.concurrent.ExecutionException failed) {
            throw new IllegalStateException("game-thread read failed", failed.getCause());
        } catch (java.util.concurrent.TimeoutException timedOut) {
            throw new IllegalStateException("game-thread read did not complete within "
                    + THREAD_DISPATCH_TIMEOUT_SECONDS + " seconds", timedOut);
        }
    }

    /** Starts local tool dispatch on its owning game thread. The bench worker waits for the returned action. */
    static <T> T onSide(ToolSide side, Supplier<T> work) throws Exception {
        if (side == ToolSide.SERVER) {
            return readServer(work);
        }
        return binding.scheduler().supply(work).get(THREAD_DISPATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /** Runs a provider read on the server thread. Call only from the bench worker. */
    static <T> T readServer(Supplier<T> read) throws Exception {
        var ticks = TianshuRuntimePorts.find(ServerTickPort.class).orElseThrow();
        var task = new FutureTask<T>(read::get);
        Runnable cancel = ticks.onNextTick(task);
        try {
            return task.get(THREAD_DISPATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } finally {
            task.cancel(false);
            cancel.run();
        }
    }

    /** A flying player can put the spawn point above the floor. Wait for two consecutive grounded samples. */
    static ActorPosition awaitLanding(String bodyId) throws Exception {
        var actor = ActorRef.body(bodyId, ToolCaller.mod(LabModuleRegistration.MOD_ID));
        return awaitStableGroundPosition(actor);
    }

    /** Waits for a stationary player receiver so fixture interactions do not depend on mid-test movement. */
    static ActorPosition awaitPlayerStanding(String playerId) throws Exception {
        return awaitStableGroundPosition(ActorRef.player(playerId, true));
    }

    private static ActorPosition awaitStableGroundPosition(ActorRef actor) throws Exception {
        var statuses = TianshuRuntimePorts.find(ActorStatusPort.class).orElseThrow();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(THREAD_DISPATCH_TIMEOUT_SECONDS);
        ActorPosition previous = null;
        do {
            var status = readServer(() -> statuses.status(actor)).get(THREAD_DISPATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!status.read() || !status.alive()) {
                throw new IllegalStateException("fixture actor unavailable while settling: " + status);
            }
            if (status.motion().onGround()) {
                ActorPosition current = new ActorPosition(status.dimension(), status.x(), status.y(), status.z());
                if (samePosition(previous, current)) {
                    return current;
                }
                previous = current;
            } else {
                previous = null;
            }
        } while (System.nanoTime() < deadline);
        throw new ActorNotSettledException(actor.id());
    }

    private static boolean samePosition(ActorPosition first, ActorPosition second) {
        if (first == null || !first.dimension().equals(second.dimension())) {
            return false;
        }
        double dx = first.x() - second.x();
        double dy = first.y() - second.y();
        double dz = first.z() - second.z();
        return dx * dx + dy * dy + dz * dz < 0.0001D;
    }

    private record Binding(ModuleRuntimeAccess runtime, ClientGameContextPort gameContext,
                           ClientScheduler scheduler, LabHostTrace host) {
    }
}
