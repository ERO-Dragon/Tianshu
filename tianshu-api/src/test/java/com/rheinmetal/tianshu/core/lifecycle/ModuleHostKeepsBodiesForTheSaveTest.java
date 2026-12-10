package com.rheinmetal.tianshu.core.lifecycle;

import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.entity.EntitySpawnPort;
import com.rheinmetal.tianshu.core.lifecycle.module.TianshuManagedModule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A world session that ends stops its modules and leaves their bodies to the save.
 *
 * <p>The other rule — a module that goes away while the world keeps running takes its bodies with it — belongs to
 * {@link EntitySpawnPort#withdrawAll(String)} and has no caller yet; withdrawing on session teardown deleted the
 * bodies from the save, which is what the save/reload acceptance run caught.</p>
 */
class ModuleHostKeepsBodiesForTheSaveTest {

    private final RecordingPort port = new RecordingPort();

    @AfterEach
    void clean() {
        TianshuRuntimePorts.unregister(EntitySpawnPort.class, port);
    }

    @Test
    void stoppingTheSessionStopsItsModulesWithoutWithdrawingTheirBodies() {
        TianshuRuntimePorts.register(EntitySpawnPort.class, port);
        TianshuModuleHost host = new TianshuModuleHost(null);
        RecordingModule module = new RecordingModule("module.a");
        host.registerOptionalModule(module);
        host.registerAll(null);
        host.prepareAll(null);
        host.startAll(null);

        host.stopAll();

        assertTrue(module.stopped, "the module was stopped with the session");
        assertEquals(List.of(), port.withdrawn,
                "bodies are world state: a closing world keeps them, and the save brings them back");
    }

    private static final class RecordingPort implements EntitySpawnPort {

        private final List<String> withdrawn = new ArrayList<>();

        @Override
        public CompletableFuture<com.rheinmetal.tianshu.api.entity.EntityActor> spawn(String moduleId, String kind,
                com.rheinmetal.tianshu.api.entity.ActorPosition position) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException("not needed here"));
        }

        @Override
        public CompletableFuture<com.rheinmetal.tianshu.api.entity.EntityActor> spawn(
                com.rheinmetal.tianshu.api.entity.BodyController controller, String kind,
                com.rheinmetal.tianshu.api.entity.ActorPosition position) {
            return spawn(controller.moduleId(), kind, position);
        }

        @Override
        public CompletableFuture<Void> release(String moduleId, String bodyId) {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<Void> release(
                com.rheinmetal.tianshu.api.entity.BodyController controller, String bodyId) {
            return release(controller.moduleId(), bodyId);
        }

        @Override
        public void withdrawAll(String moduleId) {
            withdrawn.add(moduleId);
        }
    }

    private static final class RecordingModule implements TianshuManagedModule {

        private final String id;
        private boolean stopped;

        private RecordingModule(String id) {
            this.id = id;
        }

        @Override
        public String moduleId() {
            return id;
        }

        @Override
        public void stop() {
            stopped = true;
        }
    }
}