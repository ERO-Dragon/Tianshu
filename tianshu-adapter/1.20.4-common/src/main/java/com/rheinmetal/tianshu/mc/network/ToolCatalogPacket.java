package com.rheinmetal.tianshu.mc.network;

import com.rheinmetal.tianshu.api.ModIdentity;
import com.rheinmetal.tianshu.protocol.ProtocolWireVersion;
import com.rheinmetal.tianshu.api.tool.ToolCatalogEntry;
import com.rheinmetal.tianshu.api.tool.ToolWireLimits;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;

/**
 * The server component announcing itself and the server-side tools it provides, with their server-side switch.
 *
 * <p>An empty list still means "the component is here": the client uses the packet as the signal that server tools
 * are reachable, not the list contents.</p>
 *
 * <p><b>The switch travels with the entry.</b> Sending ids alone left the client to apply its own default, and the
 * world-writing tools default to off — so an operator who enabled one on the server watched the client answer
 * {@code DISABLED} without ever sending the call. The server owns that state; the client mirrors it.</p>
 */
public record ToolCatalogPacket(List<ToolCatalogEntry> tools) implements Packet {

    public static final ResourceLocation ID = new ResourceLocation(ModIdentity.MOD_ID, "tool_catalog_v" + ProtocolWireVersion.VERSION);

    public ToolCatalogPacket {
        tools = tools == null ? List.of() : List.copyOf(tools);
        if (tools.size() > ToolWireLimits.MAX_TOOLS) {
            throw new IllegalArgumentException("too many server tools: " + tools.size());
        }
    }

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buffer) {
        buffer.writeVarInt(tools.size());
        for (ToolCatalogEntry entry : tools) {
            buffer.writeUtf(entry.toolId());
            buffer.writeBoolean(entry.enabled());
        }
    }

    public static ToolCatalogPacket read(FriendlyByteBuf buffer) {
        int count = readCount(buffer);
        List<ToolCatalogEntry> entries = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            entries.add(new ToolCatalogEntry(readId(buffer), buffer.readBoolean()));
        }
        return new ToolCatalogPacket(entries);
    }

    static String readId(FriendlyByteBuf buffer) {
        return buffer.readUtf(ToolWireLimits.MAX_TOOL_ID);
    }

    static int readCount(FriendlyByteBuf buffer) {
        int count = buffer.readVarInt();
        if (count < 0 || count > ToolWireLimits.MAX_TOOLS) {
            throw new IllegalArgumentException("invalid server tool catalog size: " + count);
        }
        return count;
    }
}
