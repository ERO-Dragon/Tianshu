package com.rheinmetal.tianshu.mc.network;

import com.rheinmetal.tianshu.api.ModIdentity;
import com.rheinmetal.tianshu.protocol.ProtocolWireVersion;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * A client asking what one entity looks like.
 *
 * <p>Pull, not push: the client asks the first time it is about to draw an entity it has no appearance for. That covers
 * the case push cannot — a body that came into view after the broadcast, on a loader with no tracking event — and it
 * asks nothing about entities nobody is drawing.</p>
 */
public record AppearanceRequestPacket(int entityId) implements CustomPacketPayload {

    public static final Type<AppearanceRequestPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(ModIdentity.MOD_ID, "appearance_request_v" + ProtocolWireVersion.VERSION));

    public static final StreamCodec<RegistryFriendlyByteBuf, AppearanceRequestPacket> STREAM_CODEC =
            StreamCodec.ofMember(AppearanceRequestPacket::encode, AppearanceRequestPacket::decode);

    public AppearanceRequestPacket {
        if (entityId < 0) {
            throw new IllegalArgumentException("entity id must not be negative: " + entityId);
        }
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    void encode(RegistryFriendlyByteBuf buffer) {
        buffer.writeVarInt(entityId);
    }

    static AppearanceRequestPacket decode(RegistryFriendlyByteBuf buffer) {
        int entityId = buffer.readVarInt();
        if (entityId < 0) {
            throw new IllegalArgumentException("invalid entity id in an appearance request: " + entityId);
        }
        return new AppearanceRequestPacket(entityId);
    }
}