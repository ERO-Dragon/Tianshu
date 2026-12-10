package com.rheinmetal.tianshu.mc.host;

import com.rheinmetal.tianshu.api.entity.AppearanceId;
import com.rheinmetal.tianshu.mc.network.AppearancePacket;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What the client last heard about each body's appearance.
 *
 * <p>A renderer asks this by entity id; nothing else on the client needs to know that a packet exists. Keeping the
 * table here — rather than in the renderer — is what lets several content mods ask about the same entity without each
 * of them keeping its own copy of the network state.</p>
 *
 * <p>Entries are dropped when the entity unloads, so an id that is reused later cannot inherit an old appearance.</p>
 */
public final class ClientAppearances {

    private static final Map<Integer, AppearanceId> byEntity = new ConcurrentHashMap<>();

    private ClientAppearances() {
    }

    /** Applies one packet: a set replaces, an empty id clears. */
    public static void accept(AppearancePacket packet) {
        if (packet.clears()) {
            byEntity.remove(packet.entityId());
            return;
        }
        AppearanceId.parse(packet.appearance())
                .ifPresentOrElse(id -> byEntity.put(packet.entityId(), id),
                        () -> byEntity.remove(packet.entityId()));
    }

    /** The appearance bound to an entity, or empty when it has none — the renderer then draws the default look. */
    public static Optional<AppearanceId> of(int entityId) {
        return Optional.ofNullable(byEntity.get(entityId));
    }

    /** Forgets one entity; called when it unloads. */
    public static void forget(int entityId) {
        byEntity.remove(entityId);
    }

    /** Forgets everything; called when the connection goes away. */
    public static void clear() {
        byEntity.clear();
    }
}