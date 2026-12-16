package com.rheinmetal.tianshu.mc.host;

import com.rheinmetal.tianshu.mc.body.WalkerBody;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.resources.ResourceLocation;

/**
 * Default humanoid for a custom body when its module supplies no appearance.
 *
 * <p>The model layer has to match the arm layout of the texture it is drawn with: a wide model under a slim skin (or
 * the other way round) samples the wrong arm UVs, which reads as torn or offset arms rather than as a skin problem.</p>
 *
 * <p>This line exposes the default <em>texture</em> but not the skin object behind it, so the layer is taken from the
 * texture itself: every default player texture is filed under {@code slim} or {@code wide}, and the two therefore
 * cannot disagree.</p>
 */
public final class BodyWalkerRenderer extends LivingEntityRenderer<WalkerBody, HumanoidModel<WalkerBody>> {

    private final ResourceLocation texture;

    private BodyWalkerRenderer(EntityRendererProvider.Context context) {
        super(context, new HumanoidModel<>(context.bakeLayer(modelLayer(DefaultPlayerSkin.getDefaultTexture()))), 0.5F);
        texture = DefaultPlayerSkin.getDefaultTexture();
    }

    // Slim and wide skins have different UV layouts for both arms.
    static ModelLayerLocation modelLayer(ResourceLocation texture) {
        return texture.getPath().contains("/slim/") ? ModelLayers.PLAYER_SLIM : ModelLayers.PLAYER;
    }

    /** The client registry requires a distinct provider instance for each registered entity type. */
    public static EntityRendererProvider<WalkerBody> provider() {
        return new EntityRendererProvider<>() {
            @Override
            public EntityRenderer<WalkerBody> create(EntityRendererProvider.Context context) {
                return new BodyWalkerRenderer(context);
            }
        };
    }

    @Override
    public ResourceLocation getTextureLocation(WalkerBody entity) {
        return texture;
    }
}