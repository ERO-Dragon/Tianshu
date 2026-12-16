package com.rheinmetal.tianshu.mc.network;

import com.rheinmetal.tianshu.api.ModIdentity;
import com.rheinmetal.tianshu.protocol.ProtocolWireVersion;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

/**
 * A client asking what one entity looks like.
 *
 * <p>Pull, not push: the client asks the first time it is about to draw an entity it has no appearance for. That covers
 * the case push cannot — a body that came into view after the broadcast, on a loader with no tracking event — and it
 * asks nothing about entities nobody is drawing.</p>
 */
public record AppearanceRequestPacket(int entityId) implements Packet {

    public static final ResourceLocation ID = new ResourceLocation(ModIdentity.MOD_ID, "appearance_request_v" + ProtocolWireVersion.VERSION);

    public AppearanceRequestPacket {
        if (entityId < 0) {
            throw new IllegalArgumentException("entity id must not be negative: " + entityId);
        }
    }

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buffer) {
        buffer.writeVarInt(entityId);
    }

    public static AppearanceRequestPacket read(FriendlyByteBuf buffer) {
        int entityId = buffer.readVarInt();
        if (entityId < 0) {
            throw new IllegalArgumentException("invalid entity id in an appearance request: " + entityId);
        }
        return new AppearanceRequestPacket(entityId);
    }
}