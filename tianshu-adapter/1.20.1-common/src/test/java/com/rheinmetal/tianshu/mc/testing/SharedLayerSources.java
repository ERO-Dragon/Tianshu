package com.rheinmetal.tianshu.mc.testing;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Finds the shared layer from a test that runs inside an adapter project.
 *
 * <p>The layer is the one {@code *-common} directory beside the adapter project, and its name follows the lines it
 * serves ({@code 1.20.4-common}, {@code 1.20.5-1.20.6-common}, ...). A test that spelled that name would have to be
 * edited on every line, so the name is discovered instead; requiring exactly one match keeps a mis-aimed lookup from
 * passing quietly against another line's sources.</p>
 */
public final class SharedLayerSources {

    private SharedLayerSources() {
    }

    /** The path of {@code relativePath}, read below the layer's {@code src/main/java}. */
    public static Path path(String relativePath) {
        return mainJava().resolve(relativePath);
    }

    /** The text of {@code relativePath}, read below the layer's {@code src/main/java}. */
    public static String read(String relativePath) throws IOException {
        return Files.readString(path(relativePath), StandardCharsets.UTF_8);
    }

    private static Path mainJava() {
        Path adapterRoot = Path.of("..").toAbsolutePath().normalize();
        List<Path> layers;
        try (var entries = Files.list(adapterRoot)) {
            layers = entries
                    .filter(Files::isDirectory)
                    .filter(entry -> entry.getFileName().toString().endsWith("-common"))
                    .toList();
        } catch (IOException failure) {
            throw new IllegalStateException("cannot list " + adapterRoot, failure);
        }
        if (layers.size() != 1) {
            throw new IllegalStateException(
                    "expected exactly one shared layer beside " + adapterRoot + ", found " + layers);
        }
        return layers.get(0).resolve("src").resolve("main").resolve("java");
    }
}
