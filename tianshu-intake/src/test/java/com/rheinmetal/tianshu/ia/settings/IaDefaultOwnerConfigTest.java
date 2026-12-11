package com.rheinmetal.tianshu.ia.settings;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.core.config.PropertyModuleConfigStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A default-owner selection embeds the module id. The speech module was renamed, and a saved choice
 * under the old id must keep pointing at it instead of silently becoming "nobody".
 */
class IaDefaultOwnerConfigTest {

    @TempDir
    Path tempDirectory;

    @Test
    void aSelectionSavedUnderTheOldModuleIdIsReadUnderTheNewOne() {
        PropertyModuleConfigStore store = new PropertyModuleConfigStore(
                tempDirectory.resolve("module.ia.properties"), LogSink.NOOP);
        store.setString("defaultOwnerParticipantId", "module.asr:second");
        store.save();
        IaDefaultOwnerConfig config = new IaDefaultOwnerConfig(store);

        assertEquals("module.intake:second", config.selection());
        assertEquals("module.intake:second", store.getString("defaultOwnerParticipantId", ""));
    }

    @Test
    void otherSelectionsAreReadAsTheyAre() {
        PropertyModuleConfigStore store = new PropertyModuleConfigStore(
                tempDirectory.resolve("module.ia.properties"), LogSink.NOOP);
        store.setString("defaultOwnerParticipantId", "module.dubhe:first");
        store.save();
        IaDefaultOwnerConfig config = new IaDefaultOwnerConfig(store);

        assertEquals("module.dubhe:first", config.selection());
    }
}