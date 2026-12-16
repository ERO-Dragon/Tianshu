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
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;

/** Default humanoid for a custom body when its module supplies no appearance. */
public final class BodyWalkerRenderer
        extends LivingEntityRenderer<WalkerBody, HumanoidRenderState, HumanoidModel<HumanoidRenderState>> {

    private final Identifier texture;

    private BodyWalkerRenderer(EntityRendererProvider.Context context, PlayerSkin skin) {
        super(context, new HumanoidModel<>(context.bakeLayer(modelLayer(skin.model()))), 0.5F);
        texture = skin.body().texturePath();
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
                return new BodyWalkerRenderer(context, DefaultPlayerSkin.getDefaultSkin());
            }
        };
    }

    @Override
    public HumanoidRenderState createRenderState() {
        return new HumanoidRenderState();
    }

    @Override
    public Identifier getTextureLocation(HumanoidRenderState state) {
        return texture;
    }
}
