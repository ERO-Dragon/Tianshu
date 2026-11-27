package com.rheinmetal.tianshu.lab.acceptance;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * The body id that a save-and-reload run leaves for the next run to look for.
 *
 * <p>One file, one meaning: written by the {@code =persist} run after it spawns a body, read by the
 * {@code =persist-check} run, removed only once that run has seen the body come back. Everything that touches it goes
 * through here, because two places reading the same file with their own idea of when to delete it is how a body under
 * test gets swept away as leftovers.</p>
 */
final class PersistedBody {

    private static final Path FILE = Path.of("tianshu-lab", "persisted-body.txt");

    private PersistedBody() {
    }

    /** The recorded body id, or empty when no run has recorded one. */
    static Optional<String> recorded() throws IOException {
        try {
            String id = Files.readString(FILE).trim();
            if (!java.util.UUID.fromString(id).toString().equals(id)) {
                throw new IOException("Invalid body UUID in " + FILE);
            }
            return Optional.of(id);
        } catch (java.nio.file.NoSuchFileException missing) {
            return Optional.empty();
        } catch (IllegalArgumentException malformed) {
            throw new IOException("Invalid body UUID in " + FILE, malformed);
        }
    }

    /** Records the body the next run has to find. */
    static void remember(String bodyId) throws IOException {
        Files.createDirectories(FILE.getParent());
        Path temporary = Files.createTempFile(FILE.getParent(), "persisted-body-", ".tmp");
        try {
            Files.writeString(temporary, bodyId);
            try {
                Files.move(temporary, FILE, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unavailable) {
                Files.move(temporary, FILE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Drops the record, once the body it names has been seen. */
    static void forget() throws IOException {
        Files.deleteIfExists(FILE);
    }
}