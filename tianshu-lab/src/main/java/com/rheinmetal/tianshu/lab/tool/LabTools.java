package com.rheinmetal.tianshu.lab.tool;

import com.rheinmetal.tianshu.api.capability.CapabilityId;
import com.rheinmetal.tianshu.api.capability.CapabilitySharing;
import com.rheinmetal.tianshu.api.capability.CapabilitySubscription;
import com.rheinmetal.tianshu.api.capability.CapabilitySubscriptions;
import com.rheinmetal.tianshu.lab.LabModuleRegistration;

import java.util.concurrent.atomic.AtomicBoolean;

/** Capability subscriptions shared by the client and server acceptance fixtures. */
public final class LabTools {

    /** Second consumer for the cross-module movement acceptance case. */
    public static final String PEER_MODULE = LabModuleRegistration.MOD_ID + ".peer";

    private static final AtomicBoolean REGISTERED = new AtomicBoolean();

    private LabTools() {
    }

    /** A dedicated server also checks the bench agent's subscriptions when it receives a tool call. */
    public static void register() {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        CapabilitySubscriptions.declare(LabModuleRegistration.MOD_ID,
                CapabilitySubscription.atomicFrom(CapabilitySharing.BASE_PROVIDER));
        CapabilitySubscriptions.declare(PEER_MODULE, CapabilitySubscription.only(CapabilityId.of("minecraft", "entity.move")));
    }
}
