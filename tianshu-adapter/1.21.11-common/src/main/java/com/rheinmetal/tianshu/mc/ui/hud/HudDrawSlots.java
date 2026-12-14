package com.rheinmetal.tianshu.mc.ui.hud;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.TextureFormat;
import com.rheinmetal.tianshu.api.ModIdentity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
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

    /** One finished square: where it lives on the texture manager, and the pixel size that image actually has. */
    record Drawn(Identifier texture, int width, int height) {}

    Drawn draw(HudShaderPrograms.Program program, int width, int height) {
        if (quad == null) {
            quad = uploadQuad();
        }
        Slot slot = next();
        slot.resize(width, height);
        slot.render(program, quad);
        return new Drawn(slot.location, slot.width(), slot.height());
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
        private final Identifier location;
        private MappableRingBuffer blocks;
        private boolean registered;

        Slot(int index) {
            location = Identifier.fromNamespaceAndPath(ModIdentity.MOD_ID, "hud_program/" + index);
        }

        int width() {
            return texture.getWidth(0);
        }

        int height() {
            return texture.getHeight(0);
        }

        private void resize(int width, int height) {
            // An animating icon asks for a slightly smaller square every frame. Rebuilding for each of those frames
            // cost one texture per frame and snapped the picture back onto whole pixels, so the square is only
            // reallocated when it has to be: when the next draw is bigger than it, or when it has shrunk to less
            // than half. The second rule is what keeps a square that was once large from being kept forever.
            int currentWidth = textureView == null ? 0 : texture.getWidth(0);
            int currentHeight = textureView == null ? 0 : texture.getHeight(0);
            boolean grows = width > currentWidth || height > currentHeight;
            boolean halves = currentWidth > 0 && currentHeight > 0
                    && width * 2 <= currentWidth && height * 2 <= currentHeight;
            if (!grows && !halves) {
                return;
            }
            super.close();
            var device = RenderSystem.getDevice();
            try {
                texture = device.createTexture(location.toString(),
                        GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT,
                        TextureFormat.RGBA8, width, height, 1, 1);
                // 1.21.11 samples through a sampler object instead of two flags on the texture: clamp on both axes,
                // and linear filtering because the GUI scales this square down while an icon animates, where nearest
                // sampling turns the edge into visible steps.
                sampler = device.createSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                        FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty());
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
