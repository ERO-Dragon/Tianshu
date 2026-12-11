package com.rheinmetal.tianshu.presence;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.core.config.PropertyModuleConfigStores;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The settings file is named after the module, not after the directory that already holds it. */
class PresenceConfigFileTest {

    @Test
    void settingsLiveInPresenceProperties(@TempDir Path directory) {
        var config = PresenceModuleConfig.create(new PropertyModuleConfigStores(directory, LogSink.NOOP));

        config.setIconSizePixels(48);
        config.save();

        assertTrue(Files.exists(directory.resolve("presence.properties")),
                "the file is presence.properties inside the kernel's module directory");
        assertFalse(Files.exists(directory.resolve("module.presence.properties")),
                "the module prefix would repeat the directory's own name");
    }
}