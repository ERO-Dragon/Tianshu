package com.rheinmetal.tianshu.echo.settings;

import com.rheinmetal.tianshu.api.LogSink;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * Where echo keeps its data and its settings, and how an older layout moves there.
 *
 * <p>Same shape as the other modules that renamed themselves: the module id stays protocol identity, while the
 * file name and the data folder are the module's own name — {@code echo.properties} and {@code echo/}. Both are
 * decided here so they cannot drift apart, and the kernel still chooses the module root.</p>
 */
public final class EchoStorage {

    /** The directory name and the settings file stem; the two always move together. */
    public static final String NAME = "echo";

    private static final String SETTINGS_FILE = NAME + ".properties";

    /** The name this module stored its data and settings under before it was renamed. */
    private static final String LEGACY_NAME = "tts";

    /**
     * The settings file names that came before {@link #SETTINGS_FILE}. They hold the same keys, so a player who
     * already configured echo keeps the enable switch, preview text and model choice instead of looking like a
     * fresh install.
     */
    private static final List<String> LEGACY_SETTINGS_FILES = List.of("module." + LEGACY_NAME + ".properties");

    private EchoStorage() {
    }

    /**
     * Resolves the data directory, moving a legacy {@code tts/} into place the first time it is seen.
     *
     * <p>When both names exist the new one wins and the legacy directory is left alone: a player who ran two
     * versions may have data in both, and merging directories behind their back is worse than leaving the old one
     * visible. A move that fails keeps the legacy directory in use and says so, rather than starting empty next to
     * a gigabyte of models that are still there.</p>
     */
    public static Path resolveDataDirectory(Path moduleDirectory, LogSink logs) {
        Path root = Objects.requireNonNull(moduleDirectory, "moduleDirectory");
        LogSink sink = logs == null ? LogSink.NOOP : logs;
        Path resolved = root.resolve(NAME);
        Path legacy = root.resolve(LEGACY_NAME);
        if (Files.isDirectory(resolved) || !Files.isDirectory(legacy)) {
            return resolved;
        }
        try {
            Files.move(legacy, resolved);
            sink.info("echo data directory renamed: " + LEGACY_NAME + " -> " + NAME);
            return resolved;
        } catch (IOException failure) {
            sink.warn("echo data directory could not be renamed, keeping " + LEGACY_NAME, failure);
            return legacy;
        }
    }

    /** Moves a settings file written under an older name into place, unless the current one already exists. */
    public static void migrateSettings(Path moduleDirectory, LogSink logs) {
        Path root = Objects.requireNonNull(moduleDirectory, "moduleDirectory");
        LogSink sink = logs == null ? LogSink.NOOP : logs;
        Path current = root.resolve(SETTINGS_FILE);
        if (Files.exists(current)) {
            return;
        }
        for (String legacyName : LEGACY_SETTINGS_FILES) {
            Path legacy = root.resolve(legacyName);
            if (!Files.exists(legacy)) {
                continue;
            }
            try {
                Files.move(legacy, current);
                sink.info("echo settings moved: " + legacy.getFileName() + " -> " + current.getFileName());
            } catch (IOException failure) {
                sink.warn("echo settings could not be renamed, keeping " + legacy.getFileName(), failure);
            }
            return;
        }
    }
}