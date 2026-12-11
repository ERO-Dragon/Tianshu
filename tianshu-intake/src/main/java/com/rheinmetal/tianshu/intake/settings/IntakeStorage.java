package com.rheinmetal.tianshu.intake.settings;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Where intake keeps its settings and its data.
 *
 * <p>The module id is protocol identity; the name in the game directory is the module's own —
 * {@code intake.properties} and {@code intake/}, both decided here so they cannot drift apart.
 * The kernel still owns the module root.</p>
 */
public final class IntakeStorage {

    /** The settings file stem and the data directory name. */
    public static final String NAME = "intake";

    private IntakeStorage() {
    }

    /** The data directory under the kernel's module root; holding the model area and the IR index cache. */
    public static Path dataDirectory(Path moduleDirectory) {
        return Objects.requireNonNull(moduleDirectory, "moduleDirectory")
                .toAbsolutePath()
                .normalize()
                .resolve(NAME);
    }
}