package com.rheinmetal.tianshu.mc.ui.hud;

import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;

import net.minecraft.client.renderer.ShaderManager;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceProvider;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** One compilation owns its diagnostics and the native include buffers requested by its shaders. */
final class ResourceShaderSource implements ShaderSource {
    private final ResourceProvider resources;
    private Map<Identifier, CachedIncludeSource> includes = new HashMap<>();
    private String unreadable;

    ResourceShaderSource(ResourceProvider resources) {
        this.resources = resources;
    }

    @Override
    public String getShader(Identifier shader, ShaderType type) {
        return read(fileOf(shader, type));
    }

    private String read(Identifier file) {
        try {
            return resources.getResourceOrThrow(file).readAllAsString();
        } catch (IOException | RuntimeException missing) {
            // The native include callback signals a missing source with null.
            unreadable = file.toString();
            return null;
        }
    }

    /**
     * Where a stage of one program lives.
     *
     * <p>26.4 dropped the converter that used to answer this: a stage is a file under the shader path whose extension
     * names the stage, and the identifier path is kept as it is — which is why the pipeline registers its programs
     * under {@code core/}, the directory vanilla's own programs live in.</p>
     */
    static Identifier fileOf(Identifier shader, ShaderType type) {
        return Identifier.fromNamespaceAndPath(shader.getNamespace(),
                ShaderManager.SHADER_PATH + "/" + shader.getPath() + type.getExtension());
    }

    /** The stage or include that failed to load, if any. */
    String problem() {
        return unreadable;
    }

    @Override
    public CachedIncludeSource getInclude(Identifier include) {
        // Vanilla include ids already carry the extension. Resolve only the files this compilation imports.
        if (includes == null || !include.getPath().endsWith(ShaderManager.SHADER_INCLUDE_EXTENSION)) {
            return null;
        }
        return includes.computeIfAbsent(include, id -> {
            String text = read(id.withPrefix(ShaderManager.SHADER_INCLUDE_PATH));
            return text == null ? null : CachedIncludeSource.create(id, text);
        });
    }

    @Override
    public void close() {
        if (includes != null) {
            includes.values().forEach(CachedIncludeSource::close);
            includes = null;
        }
    }
}
