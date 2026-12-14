package com.rheinmetal.tianshu.mc.network;

import com.rheinmetal.tianshu.api.ModIdentity;
import com.rheinmetal.tianshu.protocol.ProtocolWireVersion;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * The appearance a body is bound to, told to everyone that can see it.
 *
 * <p>An id and nothing else: the client hands it to whichever content mod declared it, and this project never learns
 * what a model is. An empty id means "no appearance" — the body keeps its default look, which is also what a client
 * does when nobody declared the id it received.</p>
 *
 * <p>Keyed by entity id rather than by body id because that is what a renderer has in hand; the mapping is per session
 * and re-sent whenever the entity starts being tracked.</p>
 */
public record AppearancePacket(int entityId, String appearance) implements CustomPacketPayload {

    /** An appearance id is at most {@code namespace:path} with two 64-character segments plus the colon. */
    public static final int MAX_APPEARANCE = 129;

    public static final Type<AppearancePacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(ModIdentity.MOD_ID, "appearance_v" + ProtocolWireVersion.VERSION));

    public static final StreamCodec<RegistryFriendlyByteBuf, AppearancePacket> STREAM_CODEC =
            StreamCodec.ofMember(AppearancePacket::encode, AppearancePacket::decode);

    public AppearancePacket {
        if (entityId < 0) {
            throw new IllegalArgumentException("entity id must not be negative: " + entityId);
        }
        appearance = appearance == null ? "" : appearance.trim();
        if (appearance.length() > MAX_APPEARANCE) {
            throw new IllegalArgumentException("appearance id is too long: " + appearance.length());
        }
    }

    /** Whether this packet clears the binding instead of setting one. */
    public boolean clears() {
        return appearance.isEmpty();
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    void encode(RegistryFriendlyByteBuf buffer) {
        buffer.writeVarInt(entityId);
        buffer.writeUtf(appearance, MAX_APPEARANCE);
    }

    static AppearancePacket decode(RegistryFriendlyByteBuf buffer) {
        int entityId = buffer.readVarInt();
        if (entityId < 0) {
            throw new IllegalArgumentException("invalid entity id in an appearance packet: " + entityId);
        }
        return new AppearancePacket(entityId, buffer.readUtf(MAX_APPEARANCE));
    }
}