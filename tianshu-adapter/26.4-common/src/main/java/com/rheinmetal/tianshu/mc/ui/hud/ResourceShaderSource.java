package com.rheinmetal.tianshu.mc.ui.hud;

import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;

import net.minecraft.client.renderer.ShaderManager;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;

import java.util.Map;

/**
 * The shaders a HUD pipeline is compiled from, read out of the loaded resource packs.
 *
 * <p>26.3 does not let a pipeline carry its GLSL any more: the device asks whoever owns the shaders for the text of
 * each stage and for every {@code #moj_import} it pulls in. The vanilla owner is the game renderer, whose shaders are
 * the GUI's own; the HUD's shaders belong to features, so the HUD brings its own source over the same resource
 * manager. This is the same shape as vanilla's ({@code ShaderType.idConverter()} in, resource text out), which is
 * what makes a feature's shader indistinguishable from a built-in one.</p>
 */
final class ResourceShaderSource implements ShaderSource {
    private final ResourceManager resources;
    private Map<Identifier, CachedIncludeSource> includes;
    /** The stage file that could not be read, for the one diagnostic that will report the failure. */
    private volatile String unreadable;
    private boolean closed;

    private ResourceShaderSource(ResourceManager resources) {
        this.resources = resources;
    }

    static ResourceShaderSource of(ResourceManager resources) {
        return new ResourceShaderSource(resources);
    }

    @Override
    public String getShader(Identifier shader, ShaderType type) {
        Identifier file = fileOf(shader, type);
        try {
            String text = resources.getResourceOrThrow(file).readAllAsString();
            unreadable = null;
            return text;
        } catch (Exception missing) {
            // Vanilla answers null here and logs the file itself. The adapter has no host logger of its own — its
            // diagnostics go through the router — so the name of the file is remembered here and travels with the
            // compile failure that this null causes.
            unreadable = file + " (" + type.getName() + ")";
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

    /** Which stage file failed to load, or null when the last read succeeded. */
    String problem() {
        return unreadable;
    }

    /**
     * The include tree, read on the first request.
     *
     * <p>Loading every include of every pack is not free, and a HUD shader that imports nothing never asks — the
     * ones shipped today do not. The map therefore waits for a shader that actually has an {@code #moj_import},
     * which leaves the common case costing one small file read per stage.</p>
     */
    @Override
    public synchronized CachedIncludeSource getInclude(Identifier include) {
        if (closed) {
            return null;
        }
        if (includes == null) {
            includes = ShaderManager.listAllIncludes(resources);
        }
        return includes.get(include);
    }

    @Override
    public synchronized void close() {
        closed = true;
        if (includes != null) {
            // Each entry owns native memory; the whole point of the interface being AutoCloseable.
            for (CachedIncludeSource include : includes.values()) {
                include.close();
            }
            includes = null;
        }
    }
}
