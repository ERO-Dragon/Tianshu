package com.rheinmetal.tianshu.echo.settings;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Where echo keeps its settings and its data.
 *
 * <p>The module id is protocol identity; the name in the game directory is the module's own — {@code echo.properties}
 * and {@code echo/}, both decided here so they cannot drift apart. The kernel still owns the module root.</p>
 */
public final class EchoStorage {

    /** The settings file stem and the data directory name. */
    public static final String NAME = "echo";

    private EchoStorage() {
    }

    /** The data directory under the kernel's module root; holding models, voices and the download staging area. */
    public static Path dataDirectory(Path moduleDirectory) {
        return Objects.requireNonNull(moduleDirectory, "moduleDirectory")
                .toAbsolutePath()
                .normalize()
                .resolve(NAME);
    }
}