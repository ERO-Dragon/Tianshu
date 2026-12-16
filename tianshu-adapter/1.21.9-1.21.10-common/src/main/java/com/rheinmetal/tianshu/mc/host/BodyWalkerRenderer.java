package com.rheinmetal.tianshu.mc.host;

import com.rheinmetal.tianshu.mc.body.WalkerBody;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.PlayerModelType;

/**
 * Default humanoid for a custom body when its module supplies no appearance.
 *
 * <p>The model layer follows the skin's own model type: a wide body baked with a slim skin (or the other way round)
 * samples the wrong arm UVs, which reads as torn or offset arms rather than as a skin problem. The texture comes from
 * the same skin the layer was chosen for, so the two cannot drift apart.</p>
 */
public final class BodyWalkerRenderer
        extends LivingEntityRenderer<WalkerBody, HumanoidRenderState, HumanoidModel<HumanoidRenderState>> {

    private final ResourceLocation texture;

    private BodyWalkerRenderer(EntityRendererProvider.Context context) {
        super(context, new HumanoidModel<>(
                context.bakeLayer(modelLayer(DefaultPlayerSkin.getDefaultSkin().model()))), 0.5F);
        texture = DefaultPlayerSkin.getDefaultTexture();
    }

    // Slim and wide skins have different UV layouts for both arms.
    static ModelLayerLocation modelLayer(PlayerModelType model) {
        return switch (model) {
            case SLIM -> ModelLayers.PLAYER_SLIM;
            case WIDE -> ModelLayers.PLAYER;
        };
    }

    /** The client registry requires a distinct provider instance for each registered entity type. */
    public static EntityRendererProvider<WalkerBody> provider() {
        return new EntityRendererProvider<>() {
            @Override
            public EntityRenderer<WalkerBody, ?> create(EntityRendererProvider.Context context) {
                return new BodyWalkerRenderer(context);
            }
        };
    }

    @Override
    public HumanoidRenderState createRenderState() {
        return new HumanoidRenderState();
    }

    @Override
    public ResourceLocation getTextureLocation(HumanoidRenderState state) {
        return texture;
    }
}