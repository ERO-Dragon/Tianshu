package com.rheinmetal.tianshu.lab.acceptance;

import com.rheinmetal.tianshu.api.entity.EntityActor;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntitySpawnPort;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.lab.LabModuleRegistration;

/**
 * Withdraws the bodies an interrupted run left behind.
 *
 * <p>Bodies are part of the world: a client killed mid-case never reaches its own release, and the next run would find
 * them still standing. Cleaning them at the start is the bench's business, not the platform's — a module's body
 * outliving the module is a documented state, and the operator command {@code /tianshu body despawn} is the way out for
 * anyone who is not the bench.</p>
 */
final class BenchBodies {

    private BenchBodies() {
    }

    /** Cleans up abandoned Lab bodies while preserving the current reload fixture. */
    static void sweep() throws Exception {
        EntitySpawnPort port = TianshuRuntimePorts.find(EntitySpawnPort.class).orElse(null);
        if (port == null) {
            return;
        }
        if ("persist-check".equalsIgnoreCase(System.getProperty("tianshu.lab.acceptance", "").trim())) {
            return;
        }
        String underTest = PersistedBody.recorded().orElse(null);
        var abandoned = AcceptanceEnvironment.readServer(() -> EntityActors.list().stream()
                .filter(body -> LabModuleRegistration.MOD_ID.equals(body.ownerModule()))
                .map(EntityActor::id).filter(id -> !id.equals(underTest)).toList());
        for (String id : abandoned) {
            port.release(LabModuleRegistration.MOD_ID, id).get(5, java.util.concurrent.TimeUnit.SECONDS);
        }
    }
}
