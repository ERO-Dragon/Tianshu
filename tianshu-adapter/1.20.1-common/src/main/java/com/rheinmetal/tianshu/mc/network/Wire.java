package com.rheinmetal.tianshu.mc.network;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;

/**
 * Turns a {@link Packet} into the buffer this line's channel API sends.
 *
 * <p>1.20.5 made the payload itself the thing a loader registers; before that a channel takes an id and a buffer,
 * so every send site would otherwise repeat "allocate, write, hand over". One place keeps the buffer allocation
 * honest: {@link Unpooled#buffer()} is what the game's own packet encoder expects, and the receiver owns releasing
 * it.</p>
 */
public final class Wire {

    private Wire() {
    }

    /** A buffer holding exactly this packet's body, ready to be sent on {@link Packet#id()}. */
    public static FriendlyByteBuf buffer(Packet packet) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        packet.write(buffer);
        return buffer;
    }
}
