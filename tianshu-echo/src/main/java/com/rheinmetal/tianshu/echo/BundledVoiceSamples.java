package com.rheinmetal.tianshu.echo;

import java.io.BufferedReader;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Installs the packaged reference recordings before the library publishes its first listing. */
final class BundledVoiceSamples {
    private static final String RESOURCE_ROOT = "/com/rheinmetal/tianshu/echo/voices/";

    private BundledVoiceSamples() {
    }

    static void installMissing(Path directory) throws IOException {
        Files.createDirectories(directory);
        try (var index = new BufferedReader(new InputStreamReader(resource("samples.list"), StandardCharsets.UTF_8))) {
            for (String name; (name = index.readLine()) != null;) {
                install(directory, name);
            }
        }
    }

    static synchronized Path install(Path directory, String name) throws IOException {
        if (!name.matches("[A-Za-z0-9_-]+\\.wav")) throw new IOException("Invalid bundled voice filename: " + name);
        Files.createDirectories(directory);
        Path target = directory.resolve(name);
        if (Files.isRegularFile(target)) return target;
        Path staged = Files.createTempFile(directory, ".voice-", ".tmp");
        try (InputStream audio = resource(name)) {
            Files.copy(audio, staged, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(staged, target);
            } catch (FileAlreadyExistsException race) {
                if (!Files.isRegularFile(target)) throw race;
            }
            return target;
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static InputStream resource(String name) throws IOException {
        InputStream stream = BundledVoiceSamples.class.getResourceAsStream(RESOURCE_ROOT + name);
        if (stream == null) throw new FileNotFoundException(RESOURCE_ROOT + name);
        return stream;
    }
}
