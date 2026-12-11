package com.rheinmetal.tianshu.intake;

import com.rheinmetal.tianshu.api.LogSink;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The module's data directory under the kernel's module root: {@code intake/}, holding the model
 * download area ({@code model/}) and the IR index cache ({@code index/}).
 *
 * <p>It used to be {@code asr/}. The rename must not cost a player the model they already downloaded,
 * so the first start under the new name moves the old directory into place. A move that fails keeps
 * the legacy directory in use and says so in the log, rather than starting over with no models.</p>
 */
public final class IntakeDataDirectory {

    /** The name this module owns under the module root. */
    public static final String NAME = "intake";

    private static final String LEGACY_NAME = "asr";

    private IntakeDataDirectory() {
    }

    /**
     * Resolves the data directory, moving a legacy {@code asr/} into place the first time it is seen.
     *
     * <p>When both names exist the new one wins and the legacy directory is left alone: a player who
     * ran two versions may have data in both, and merging directories behind their back is worse than
     * leaving the old one visible.</p>
     */
    public static Path resolve(Path moduleDirectory, LogSink logs) {
        LogSink sink = logs == null ? LogSink.NOOP : logs;
        Path resolved = moduleDirectory.resolve(NAME);
        Path legacy = moduleDirectory.resolve(LEGACY_NAME);
        if (Files.isDirectory(resolved) || !Files.isDirectory(legacy)) {
            return resolved;
        }
        try {
            Files.move(legacy, resolved);
            sink.info("intake data directory renamed: " + LEGACY_NAME + " -> " + NAME);
            return resolved;
        } catch (IOException failure) {
            sink.warn("intake data directory could not be renamed, keeping " + LEGACY_NAME, failure);
            return legacy;
        }
    }
}