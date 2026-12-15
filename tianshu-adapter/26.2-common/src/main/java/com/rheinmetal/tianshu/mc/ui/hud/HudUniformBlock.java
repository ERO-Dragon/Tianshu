package com.rheinmetal.tianshu.mc.ui.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudUniformSink;
import com.rheinmetal.tianshu.mc.ui.hud.HudShaderPrograms.Slot;
import com.rheinmetal.tianshu.mc.ui.hud.HudShaderPrograms.Slot.Kind;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Layout and render-thread scratch space for one program. Offsets follow std140 declaration order. */
final class HudUniformBlock implements HudUniformSink {
    private record Member(Kind kind, int offset) {}

    private final Map<String, Member> members = new HashMap<>();
    private final byte[] defaults;
    private final ByteBuffer values;
    private float time;

    HudUniformBlock(List<Slot> slots) {
        int end = 0;
        for (Slot slot : slots) {
            Kind kind = slot.kind();
            int offset = align(end, kind.alignment());
            if (members.put(slot.name(), new Member(kind, offset)) != null) {
                throw new IllegalArgumentException("Duplicate HUD uniform " + slot.name());
            }
            end = offset + kind.size();
        }
        values = ByteBuffer.allocate(align(end, 16)).order(ByteOrder.nativeOrder());
        for (Member member : members.values()) {
            if (member.kind() == Kind.MAT4) {
                for (int i = 0; i < 4; i++) {
                    values.putFloat(member.offset() + (4 * i + i) * Float.BYTES, 1.0F);
                }
            }
        }
        defaults = values.array().clone();
    }

    private static int align(int offset, int alignment) {
        return (offset + alignment - 1) / alignment * alignment;
    }

    int size() {
        return defaults.length;
    }

    void reset(float frameTimeSeconds) {
        time = frameTimeSeconds;
        values.clear().put(defaults).flip();
    }

    /** Writes the block into a mapped view, which the caller unmaps (and therefore commits) when it closes. */
    void writeTo(ByteBuffer destination) {
        destination.put(values.array());
    }

    @Override
    public float frameTimeSeconds() {
        return time;
    }

    private int offset(String name, Kind kind) {
        Member member = members.get(name);
        return member != null && member.kind() == kind ? member.offset() : -1;
    }

    @Override
    public boolean setFloat(String name, float value) {
        int at = offset(name, Kind.FLOAT);
        if (at < 0) {
            return false;
        }
        values.putFloat(at, value);
        return true;
    }

    @Override
    public boolean setInt(String name, int value) {
        int at = offset(name, Kind.INT);
        if (at < 0) {
            return false;
        }
        values.putInt(at, value);
        return true;
    }

    @Override
    public boolean setVec2(String name, float x, float y) {
        int at = offset(name, Kind.VEC2);
        if (at < 0) {
            return false;
        }
        values.putFloat(at, x).putFloat(at + 4, y);
        return true;
    }

    @Override
    public boolean setVec3(String name, float x, float y, float z) {
        int at = offset(name, Kind.VEC3);
        if (at < 0) {
            return false;
        }
        values.putFloat(at, x).putFloat(at + 4, y).putFloat(at + 8, z);
        return true;
    }

    @Override
    public boolean setVec4(String name, float x, float y, float z, float w) {
        int at = offset(name, Kind.VEC4);
        if (at < 0) {
            return false;
        }
        values.putFloat(at, x).putFloat(at + 4, y).putFloat(at + 8, z).putFloat(at + 12, w);
        return true;
    }
}
