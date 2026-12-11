package com.rheinmetal.tianshu.echo.settings;

import com.rheinmetal.tianshu.api.IGameEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Where echo keeps its settings, its models and its voice library.
 *
 * <p>One name decides both places: {@code config/Tianshu/module/echo/} for the data and
 * {@code config/Tianshu/module/echo.properties} for the settings. They used to be {@code tts} and
 * {@code module.tts.properties}; a module whose jar, id and pages are all "echo" should not keep a
 * folder named after its protocol vocabulary. {@link #migrate} moves an older layout once, so a
 * player who already downloaded gigabytes of models does not download them again.</p>
 */
public final class EchoStorage {

    /** The directory name and the settings file stem; the two always move together. */
    public static final String NAME = "echo";

    /** The name this module stored its data under before it was renamed. */
    static final String LEGACY_NAME = "tts";

    private EchoStorage() {
    }

    /**
     * Moves the older layout onto the current one.
     *
     * <p>Idempotent and best effort: a target that already exists is never overwritten, and a failed
     * move only costs the player a re-download — it must not stop the module from starting.</p>
     */
    public static void migrate(Path moduleDirectory, IGameEnvironment env) {
        if (moduleDirectory == null) {
            return;
        }
        Path root = moduleDirectory.toAbsolutePath().normalize();
        move(root.resolve(LEGACY_NAME), root.resolve(NAME), env);
        move(root.resolve("module." + LEGACY_NAME + ".properties"), root.resolve(NAME + ".properties"), env);
    }

    private static void move(Path from, Path to, IGameEnvironment env) {
        if (!Files.exists(from) || Files.exists(to)) {
            return;
        }
        try {
            Path parent = to.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.move(from, to);
            info(env, "Echo storage moved: " + from.getFileName() + " -> " + to.getFileName());
        } catch (Exception failure) {
            warn(env, "Echo storage could not be moved from " + from + " to " + to + ": " + failure.getMessage());
        }
    }

    private static void info(IGameEnvironment env, String message) {
        if (env != null) {
            env.info(message);
        }
    }

    private static void warn(IGameEnvironment env, String message) {
        if (env != null) {
            env.warn(message);
        }
    }
}