package com.rheinmetal.tianshu.fabric;

import com.rheinmetal.tianshu.mc.body.WalkerBody;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.resources.Identifier;

/**
 * The default look of a walking body: a humanoid with the default player skin.
 *
 * <p>The platform does not render bodies; this is simply the built-in carrier's own choice, and a third-party
 * carrier brings its own renderer instead.</p>
 */
public final class FabricBodyWalkerRenderer
        extends LivingEntityRenderer<WalkerBody, HumanoidRenderState, HumanoidModel<HumanoidRenderState>> {

    public FabricBodyWalkerRenderer(EntityRendererProvider.Context context) {
        super(context, new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER)), 0.5F);
    }

    /**
     * A fresh provider for one entity type.
     *
     * <p>26.4's client registry rejects a second registration of the same <em>value</em> as well as the same key.
     * A stateless method reference is a single instance for the whole call site, so handing
     * {@code FabricBodyWalkerRenderer::new} to two entity types reads as "duplicate value". One object per type
     * keeps each registration its own.</p>
     */
    public static EntityRendererProvider<WalkerBody> provider() {
        return new EntityRendererProvider<WalkerBody>() {
            @Override
            public EntityRenderer<WalkerBody, ?> create(EntityRendererProvider.Context context) {
                return new FabricBodyWalkerRenderer(context);
            }
        };
    }

    /** A renderer owns the state it is handed; there is nothing body-specific to carry beyond the humanoid part. */
    @Override
    public HumanoidRenderState createRenderState() {
        return new HumanoidRenderState();
    }

    @Override
    public Identifier getTextureLocation(HumanoidRenderState state) {
        return DefaultPlayerSkin.getDefaultTexture();
    }
}
