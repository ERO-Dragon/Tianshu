package com.rheinmetal.tianshu.mc.host;

import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.resources.PlayerSkin;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

class BodyWalkerRendererTest {
    @Test
    void armGeometryMatchesTheSkinLayout() {
        assertEquals(ModelLayers.PLAYER_SLIM, BodyWalkerRenderer.modelLayer(PlayerSkin.Model.SLIM));
        assertEquals(ModelLayers.PLAYER, BodyWalkerRenderer.modelLayer(PlayerSkin.Model.WIDE));
    }

    @Test
    void eachRegisteredTypeHasItsOwnProvider() {
        assertNotSame(BodyWalkerRenderer.provider(), BodyWalkerRenderer.provider());
    }
}
