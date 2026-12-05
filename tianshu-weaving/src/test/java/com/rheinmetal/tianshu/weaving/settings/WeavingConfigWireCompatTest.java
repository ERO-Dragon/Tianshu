package com.rheinmetal.tianshu.weaving.settings;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.core.config.PropertyModuleConfigStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The wire compatibility is endpoint data, so it lives in the same entry-override key as the reasoning
 * ladder: one line per entry, inherited when absent.
 */
class WeavingConfigWireCompatTest {

    @TempDir
    Path tempDir;

    @Test
    void byteLimitsReadPositiveOverridesAndUseDefaultsForInvalidValues() throws Exception {
        var properties = tempDir.resolve("config.properties");
        java.nio.file.Files.writeString(properties, "responseLimitBytes=8192\nsessionTurnLimitBytes=16384\n");
        assertEquals(8192, config().responseLimitBytes());
        assertEquals(16384, config().sessionTurnLimitBytes());
        java.nio.file.Files.writeString(properties, "responseLimitBytes=-1\nsessionTurnLimitBytes=0\n");
        assertEquals(32 * 1024 * 1024, config().responseLimitBytes());
        assertEquals(64 * 1024 * 1024, config().sessionTurnLimitBytes());
    }

    @Test
    void anEntryOverrideSurvivesAReload() {
        WeavingConfig config = config();
        LlmWireCompat compat = new LlmWireCompat(false, LlmWireCompat.MaxTokensField.MAX_COMPLETION_TOKENS);

        config.setLlmWireCompat("alpha", compat);
        config.save();

        assertEquals(compat, config().getLlmWireCompat("alpha"));
    }

    @Test
    void clearingTheOverrideRestoresInheritance() {
        WeavingConfig config = config();
        config.setLlmWireCompat("alpha", new LlmWireCompat(false, LlmWireCompat.MaxTokensField.MAX_COMPLETION_TOKENS));
        config.setLlmWireCompat("alpha", null);
        config.save();

        assertNull(config().getLlmWireCompat("alpha"));
    }

    @Test
    void theActiveEntryInheritsTheShippedProviderDefault() {
        WeavingConfig config = config();
        config.setLlmModels(List.of(new WeavingModelEntry(
                "alpha", "alpha", "deepseek", "https://api.deepseek.com/v1",
                List.of(new WeavingModelSpec("deepseek-flash", "deepseek-flash", 102_400)), "deepseek-flash")));
        config.setLlmActiveModelId("alpha");

        assertEquals(LlmWireCompat.DEFAULT, config.getLlmWireCompat(),
                "the shipped provider profile defines the compatibility of an entry that overrides nothing");
    }

    @Test
    void switchingModelsAfterReloadUsesOnlyTheirOwnTiers() {
        var off = new LlmReasoningProfile(LlmReasoningWire.OPENAI_EFFORT, true, List.of(), 0);
        var high = new LlmReasoningProfile(LlmReasoningWire.OPENAI_EFFORT, false, List.of("high"), 0);
        var relay = new WeavingModelEntry("relay", "relay", "custom", "https://relay.test/v1",
                List.of(WeavingModelSpec.of("a").withReasoning(off), WeavingModelSpec.of("b").withReasoning(high)),
                "a");
        WeavingConfig config = config();
        config.setLlmModels(List.of(relay));
        config.save();
        WeavingConfig loaded = config();
        assertEquals(off, loaded.getLlmReasoningProfile());
        loaded.setLlmRemoteModel("b");
        loaded.save();
        assertEquals(high, config().getLlmReasoningProfile());
        loaded.setLlmRemoteModel("new-model");
        assertEquals(LlmReasoningProfile.NONE, loaded.getLlmReasoningProfile());
    }

    private WeavingConfig config() {
        return new WeavingConfig(
                new PropertyModuleConfigStore(tempDir.resolve("config.properties"), LogSink.NOOP),
                tempDir,
                () -> "en_us"
        );
    }
}