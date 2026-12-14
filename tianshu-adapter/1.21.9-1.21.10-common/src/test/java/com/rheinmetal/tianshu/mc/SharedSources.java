package com.rheinmetal.tianshu.mc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Where this Minecraft line's shared layer sits on disk.
 *
 * <p>Boundary tests read the source text of files they are not allowed to link against, and the shared tree is named
 * after the line it serves — {@code 1.21-1.21.1-common} on one branch, {@code 1.21.2-1.21.4-common} on the next. Writing
 * that name into each test made every version branch fail for a reason that has nothing to do with the code under test,
 * so the name comes from the adapter's own manifest: Gradle runs a test from the adapter project directory, which is
 * exactly where {@code adapter.properties} lives.</p>
 */
public final class SharedSources {

    private static final Path LAYER = resolve();

    /** A path inside the shared layer, e.g. {@code src/main/java/com/rheinmetal/tianshu/mc/host/GameEnvironment.java}. */
    public static Path layer(String relative) {
        return LAYER.resolve(relative);
    }

    /** The same as a string, for the tests that build paths by concatenation. */
    public static String layerString(String relative) {
        String resolved = layer(relative).toString();
        // A directory keeps its separator: callers append a file name to the returned value.
        return relative.endsWith("/") ? resolved + java.io.File.separatorChar : resolved;
    }

    private static Path resolve() {
        try {
            for (String line : Files.readAllLines(Path.of("adapter.properties"))) {
                if (line.startsWith("shared_layer=")) {
                    return Path.of("..", line.substring("shared_layer=".length()).trim());
                }
            }
        } catch (IOException absent) {
            throw new IllegalStateException(
                    "cannot read adapter.properties; run this test from an adapter project directory", absent);
        }
        throw new IllegalStateException("adapter.properties has no shared_layer entry");
    }

    private SharedSources() {
    }
}