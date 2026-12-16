package com.rheinmetal.tianshu.mc.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

/**
 * One message on the project's own channel, in the shape every Minecraft line before 1.20.5 understands.
 *
 * <p>1.20.5 replaced hand-written buffers with payload records and stream codecs; this line still speaks
 * {@link FriendlyByteBuf} per channel id, so a packet is "an id, a writer and a reader beside it". Keeping that
 * shape in one small interface is what lets the two loaders differ only in how they register the channel and where
 * they hop threads.</p>
 *
 * <p>Every packet is immutable and validates its own fields in the compact constructor: the bytes arrive from a peer,
 * so the reader is the one place that has to distrust them.</p>
 */
public interface Packet {

    /** The channel id this packet travels on. */
    ResourceLocation id();

    /** Writes the body, without the id: the channel already knows it. */
    void write(FriendlyByteBuf buffer);
}
