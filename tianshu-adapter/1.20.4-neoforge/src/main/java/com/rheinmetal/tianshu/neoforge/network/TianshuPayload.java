package com.rheinmetal.tianshu.neoforge.network;

import com.rheinmetal.tianshu.mc.network.Packet;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * The bridge between the shared wire format and this era's NeoForge payload protocol.
 *
 * <p>The shared layer names a message by an id and writes it into a bare {@link FriendlyByteBuf}. Before 1.20.5 NeoForge
 * has no channel object to hand that to: registration is per payload type, through a registrar that takes a reader
 * function and a handler. This payload is the smallest thing that fits: it keeps the shared packet as it was read and
 * answers the registrar with the id it was registered under, which is all the dispatch needs.</p>
 *
 * <p>Nothing about the bytes changes here — {@link #write} is the packet's own writer — so a payload on this channel and
 * a payload on the Fabric channel carry exactly the same body.</p>
 */
public record TianshuPayload<P extends Packet>(P packet) implements CustomPacketPayload {

    public TianshuPayload {
        if (packet == null) {
            throw new IllegalArgumentException("packet");
        }
    }

    @Override
    public void write(FriendlyByteBuf buffer) {
        packet.write(buffer);
    }

    @Override
    public ResourceLocation id() {
        return packet.id();
    }
}
