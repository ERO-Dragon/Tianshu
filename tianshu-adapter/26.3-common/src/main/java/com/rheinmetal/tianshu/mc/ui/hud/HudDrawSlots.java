package com.rheinmetal.tianshu.mc.ui.hud;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.rheinmetal.tianshu.api.ModIdentity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;
import org.joml.Vector4fc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * GuiGraphicsExtractor samples its blits after all HUD layers have run. Each draw therefore needs a distinct image
 * until the next frame, including two draws of the same program at different sizes.
 */
final class HudDrawSlots implements AutoCloseable {
    private static final int QUAD_VERTEX_COUNT = 4;
    // Fragments discarded by a shader must not expose the previous draw in a reused slot.
    private static final Optional<Vector4fc> CLEAR_TRANSPARENT = Optional.of(new Vector4f(0.0F));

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
        int size = QUAD_VERTEX_COUNT * DefaultVertexFormat.POSITION_TEX.getVertexSize();
        ByteBuffer vertices = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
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
            // The render system owns the sampler across resizes. Linear filtering keeps scaled icons smooth.
            sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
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
                        GpuFormat.RGBA8_UNORM, width, height, 1, 1);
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
            GpuBufferSlice block = upload(program.uniforms());
            try (var pass = encoder.createRenderPass(location::toString, textureView, CLEAR_TRANSPARENT)) {
                // The pass binds what the device finished compiling, not the declaration it was compiled from.
                pass.setPipeline(program.compiled());
                if (block != null) {
                    pass.setUniform(HudShaderPrograms.BLOCK, block);
                }
                pass.setVertexBuffer(0, vertices.slice());
                // RenderPass takes the vertex and instance counts before the two starting offsets.
                pass.draw(QUAD_VERTEX_COUNT, 1, 0, 0);
            } finally {
                // rotate inserts the fence that protects the submitted draw.
                if (block != null) {
                    blocks.rotate();
                }
            }
        }

        /**
         * Writes the block into a mappable ring buffer and returns the slice the draw binds. A mapped slice is still
         * how 26.2 hands CPU bytes to a GPU buffer; the ring plus the rotate after the draw is what keeps a submitted
         * draw from reading the next frame's bytes.
         */
        private GpuBufferSlice upload(HudUniformBlock uniforms) {
            if (uniforms.size() == 0) {
                return null;
            }
            if (blocks == null || blocks.size() < uniforms.size()) {
                if (blocks != null) {
                    blocks.close();
                    blocks = null;
                }
                blocks = new MappableRingBuffer(() -> "Tianshu HUD uniforms " + location,
                        GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, uniforms.size());
            }
            GpuBufferSlice slice = blocks.currentBuffer().slice();
            try (var mapped = slice.map(false, true)) {
                uniforms.writeTo(mapped.data());
            }
            return slice;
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
