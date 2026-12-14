package com.rheinmetal.tianshu.mc.ui.hud;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.TextureFormat;
import com.rheinmetal.tianshu.api.ModIdentity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.ResourceLocation;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;

/**
 * GuiGraphics samples its blits after all HUD layers have run. Each draw therefore needs a distinct image
 * until the next frame, including two draws of the same program at different sizes.
 */
final class HudDrawSlots implements AutoCloseable {
    private final List<Slot> slots = new ArrayList<>();
    private int used;
    private GpuBuffer quad;

    void beginFrame() {
        while (slots.size() > used) {
            slots.removeLast().release();
        }
        used = 0;
    }

    Slot next() {
        if (used == slots.size()) {
            slots.add(new Slot(used));
        }
        return slots.get(used++);
    }

    ResourceLocation draw(HudShaderPrograms.Program program, int width, int height) {
        if (quad == null) {
            quad = uploadQuad();
        }
        Slot slot = next();
        slot.resize(width, height);
        slot.render(program, quad);
        return slot.location;
    }

    private static GpuBuffer uploadQuad() {
        // POSITION_TEX in clip space, as a triangle strip. The GUI samples v=0 at the top of its blit.
        ByteBuffer vertices = ByteBuffer.allocateDirect(4 * 5 * Float.BYTES).order(ByteOrder.nativeOrder());
        vertices.asFloatBuffer().put(new float[]{
                -1,  1, 0, 0, 1,
                -1, -1, 0, 0, 0,
                 1,  1, 0, 1, 1,
                 1, -1, 0, 1, 0
        });
        return RenderSystem.getDevice().createBuffer(() -> "Tianshu HUD quad", GpuBuffer.USAGE_VERTEX, vertices);
    }

    @Override
    public void close() {
        used = 0;
        beginFrame();
        if (quad != null) {
            quad.close();
            quad = null;
        }
    }

    static final class Slot extends AbstractTexture {
        private final ResourceLocation location;
        private MappableRingBuffer blocks;
        private boolean registered;

        Slot(int index) {
            location = ResourceLocation.fromNamespaceAndPath(ModIdentity.MOD_ID, "hud_program/" + index);
        }

        private void resize(int width, int height) {
            if (textureView != null && texture.getWidth(0) == width && texture.getHeight(0) == height) {
                return;
            }
            super.close();
            var device = RenderSystem.getDevice();
            try {
                texture = device.createTexture(location.toString(),
                        GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT,
                        TextureFormat.RGBA8, width, height, 1, 1);
                setClamp(true);
                setFilter(false, false);
                textureView = device.createTextureView(texture);
                if (!registered) {
                    Minecraft.getInstance().getTextureManager().register(location, this);
                    registered = true;
                }
            } catch (RuntimeException failure) {
                super.close();
                throw failure;
            }
        }

        private void render(HudShaderPrograms.Program program, GpuBuffer vertices) {
            CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
            GpuBuffer block = upload(encoder, program.uniforms());
            try (var pass = encoder.createRenderPass(location::toString, textureView, OptionalInt.of(0))) {
                pass.setPipeline(program.pipeline());
                if (block != null) {
                    pass.setUniform(HudShaderPrograms.BLOCK, block);
                }
                pass.setVertexBuffer(0, vertices);
                pass.draw(0, 4);
            } finally {
                // rotate inserts the fence that protects the submitted draw.
                if (block != null) {
                    blocks.rotate();
                }
            }
        }

        private GpuBuffer upload(CommandEncoder encoder, HudUniformBlock uniforms) {
            if (uniforms.size() == 0) {
                return null;
            }
            if (blocks == null || blocks.size() < uniforms.size()) {
                if (blocks != null) {
                    blocks.close();
                    blocks = null;
                }
                int alignment = Math.max(16, RenderSystem.getDevice().getUniformOffsetAlignment());
                int capacity = Math.ceilDiv(uniforms.size(), alignment) * alignment;
                blocks = new MappableRingBuffer(() -> "Tianshu HUD uniforms " + location,
                        GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, capacity);
            }
            GpuBuffer buffer = blocks.currentBuffer();
            try (var mapped = encoder.mapBuffer(buffer, false, true)) {
                uniforms.writeTo(mapped.data());
            }
            return buffer;
        }

        private void release() {
            if (registered) {
                Minecraft.getInstance().getTextureManager().release(location);
            } else {
                close();
            }
        }

        @Override
        public void close() {
            registered = false;
            super.close();
            if (blocks != null) {
                blocks.close();
                blocks = null;
            }
        }
    }
}
