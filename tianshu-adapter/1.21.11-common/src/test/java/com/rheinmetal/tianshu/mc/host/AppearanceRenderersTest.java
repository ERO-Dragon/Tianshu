package com.rheinmetal.tianshu.mc.host;

import com.rheinmetal.tianshu.api.entity.AppearanceId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppearanceRenderersTest {

    private static final AppearanceId ORB = AppearanceId.parse("example_radar:orb").orElseThrow();

    @AfterEach
    void cleanUp() {
        AppearanceRenderers.unregisterAll("example_radar");
        ClientAppearances.clear();
    }

    @Test
    void onlyASentRequestSuppressesSubsequentFrames() {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        for (int frame = 0; frame < 4; frame++) {
            ClientAppearances.requestIfNeeded(17, ignored -> attempts.incrementAndGet() == 2);
        }
        assertEquals(2, attempts.get());
        ClientAppearances.forget(17);
        ClientAppearances.requestIfNeeded(17, ignored -> attempts.incrementAndGet() == 3);
        assertEquals(3, attempts.get());
    }

    @Test
    void onlyTheNamespaceOwnerMayAnswerForAnId() {
        // The same rule the entity declarations follow: an id belongs to the module that names it.
        assertThrows(IllegalArgumentException.class,
                () -> AppearanceRenderers.register("someone_else", ORB, frame -> true));
        assertFalse(AppearanceRenderers.declared(ORB));
    }

    @Test
    void anUndeclaredIdHasNoRendererSoTheBodyKeepsItsDefaultLook() {
        assertTrue(AppearanceRenderers.find(ORB).isEmpty());
        assertFalse(AppearanceRenderers.declared(ORB));
        assertTrue(AppearanceRenderers.find(null).isEmpty());
    }

    @Test
    void theProviderCanTakeItsRendererBack() {
        AppearanceRenderers.register("example_radar", ORB, frame -> true);

        assertTrue(AppearanceRenderers.declared(ORB));
        assertTrue(AppearanceRenderers.find(ORB).isPresent());

        AppearanceRenderers.unregister(ORB);

        assertTrue(AppearanceRenderers.find(ORB).isEmpty());
    }

    @Test
    void unregisteringOneModuleLeavesOtherModulesAlone() {
        AppearanceId other = AppearanceId.parse("other_mod:lamp").orElseThrow();
        AppearanceRenderers.register("example_radar", ORB, frame -> true);
        AppearanceRenderers.register("other_mod", other, frame -> true);

        AppearanceRenderers.unregisterAll("example_radar");

        assertTrue(AppearanceRenderers.find(ORB).isEmpty());
        assertTrue(AppearanceRenderers.declared(other));

        AppearanceRenderers.unregisterAll("other_mod");
    }
}
