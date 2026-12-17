package com.rheinmetal.tianshu.mc.host;

import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

class BodyWalkerRendererTest {
    @Test
    void armGeometryMatchesTheSkinLayout() {
        assertEquals(ModelLayers.PLAYER_SLIM, BodyWalkerRenderer.modelLayer(
                ResourceLocation.withDefaultNamespace("textures/entity/player/slim/steve.png")));
        assertEquals(ModelLayers.PLAYER, BodyWalkerRenderer.modelLayer(
                ResourceLocation.withDefaultNamespace("textures/entity/player/wide/steve.png")));
    }

    @Test
    void eachRegisteredTypeHasItsOwnProvider() {
        assertNotSame(BodyWalkerRenderer.provider(), BodyWalkerRenderer.provider());
    }
}