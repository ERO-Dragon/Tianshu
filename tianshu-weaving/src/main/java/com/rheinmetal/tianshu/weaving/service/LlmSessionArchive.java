package com.rheinmetal.tianshu.weaving.service;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.rheinmetal.tianshu.weaving.contract.LLMToolSpecPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMSessionResultPayload.PromptMeasurement;
import com.rheinmetal.tianshu.weaving.contract.LLMSessionResultPayload.SessionEntry;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload.MessageItemPayload;

import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.channels.Channels;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/** An immutable initial snapshot (also reads legacy full snapshots) plus committed JSONL turns. */
record LlmSessionArchive(String owner, UUID id, Path file) {
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Pattern SIMPLE_OWNER = Pattern.compile("[a-z0-9_-][a-z0-9._-]{0,99}(?<!\\.)");
    private static final Pattern DEVICE = Pattern.compile("(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?");

    private static final Pattern ARCHIVE_NAME = Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2})_([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\.json");

    private static Path ownerFolder(Path root, String owner) {
        Path folder = root.resolve(directoryName(owner));
        if (Files.isSymbolicLink(folder)) {
            throw storageFailure(new IOException("Invalid session directory"));
        }
        return folder;
    }

    static LlmSessionArchive create(Path root, String owner) {
        UUID id = UUID.randomUUID();
        Path file = ownerFolder(root, owner).resolve(LocalDate.now() + "_" + id + ".json");
        return new LlmSessionArchive(owner, id, file);
    }

    private static String directoryName(String owner) {
        if (SIMPLE_OWNER.matcher(owner).matches() && !DEVICE.matcher(owner).matches()) {
            return owner;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(owner.getBytes(StandardCharsets.UTF_8));
            return "~" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static List<SessionEntry> list(Path root, String owner) {
        var result = new ArrayList<SessionEntry>();
        try (var files = Files.newDirectoryStream(ownerFolder(root, owner), "*.json")) {
            for (var file : files) {
                var match = ARCHIVE_NAME.matcher(file.getFileName().toString());
                if (match.matches() && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    result.add(new SessionEntry(match.group(2), match.group(1)));
                }
            }
        } catch (java.nio.file.NoSuchFileException absent) {
            return List.of();
        } catch (IOException | java.nio.file.DirectoryIteratorException failure) {
            throw storageFailure(failure);
        }
        result.sort(Comparator.comparing(SessionEntry::creationDate).reversed().thenComparing(SessionEntry::sessionId));
        return result;
    }

    static LlmSessionArchive locate(Path root, String owner, String sessionId) {
        return locate(root, owner, sessionId, false);
    }

    static LlmSessionArchive locate(Path root, String owner, String sessionId, boolean includeDeleting) {
        UUID id;
        try {
            id = UUID.fromString(sessionId == null ? "" : sessionId);
        } catch (IllegalArgumentException invalid) {
            throw missing();
        }
        Path folder = ownerFolder(root, owner);
        try (var files = Files.newDirectoryStream(folder, "*_" + id + ".json*")) {
            for (Path candidate : files) {
                String name = candidate.getFileName().toString();
                if (includeDeleting && name.endsWith(".json.deleting") && Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
                    return new LlmSessionArchive(owner, id, candidate.resolveSibling(name.substring(0, name.length() - ".deleting".length())));
                }
                if (name.endsWith(".json") && Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
                    return new LlmSessionArchive(owner, id, candidate);
                }
            }
        } catch (java.nio.file.NoSuchFileException absent) {
            throw missing();
        } catch (IOException | java.nio.file.DirectoryIteratorException failure) {
            throw storageFailure(failure);
        }
        throw missing();
    }

    void delete() {
        Path marker = file.resolveSibling(file.getFileName() + ".deleting");
        try {
            if (!Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) {
                Files.move(file, marker);
            }
            Files.deleteIfExists(journal());
            Files.delete(marker);
        } catch (IOException failure) {
            throw storageFailure(failure);
        }
    }

    Loaded load() {
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Snapshot snapshot = JSON.fromJson(reader, Snapshot.class);
            if (snapshot == null || !owner.equals(snapshot.owner()) || !id.toString().equals(snapshot.sessionId())
                    || snapshot.messages() == null) {
                throw new IOException("Invalid session snapshot");
            }
            return replay(snapshot);
        } catch (IOException | JsonParseException failure) {
            throw storageFailure(failure);
        }
    }

    private Path journal() {
        String name = file.getFileName().toString();
        return file.resolveSibling(name.substring(0, name.length() - ".json".length()) + ".jsonl");
    }

    record Loaded(List<MessageItemPayload> messages, List<LLMToolSpecPayload> tools, long journalBytes, PromptMeasurement lastRequest) {}

    private record TurnRecord(int start, List<MessageItemPayload> messages, PromptMeasurement lastRequest) {}

    private Loaded replay(Snapshot initial) throws IOException {
        var history = new ArrayList<>(initial.messages());
        long committedBytes = 0;
        PromptMeasurement lastRequest = null;
        // Scan for a commit marker before decoding. A torn suffix can be arbitrarily large.
        try (var channel = FileChannel.open(journal(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            var scan = ByteBuffer.allocate(8192);
            var input = Channels.newInputStream(channel);
            long position = 0;
            while (channel.read(scan, position) > 0) {
                scan.flip();
                while (scan.hasRemaining()) {
                    position++;
                    if (scan.get() != '\n') continue;
                    channel.position(committedBytes);
                    var segment = ByteWindowInputStream.segment(input, position - committedBytes);
                    var turn = JSON.fromJson(new InputStreamReader(segment, StandardCharsets.UTF_8), TurnRecord.class);
                    if (turn == null || turn.start() != history.size() || turn.messages() == null
                            || turn.messages().size() < 2 || turn.messages().stream().anyMatch(java.util.Objects::isNull)
                            || !"assistant".equals(turn.messages().get(turn.messages().size() - 1).role())) {
                        throw new IOException("Invalid session turn");
                    }
                    history.addAll(turn.messages());
                    lastRequest = turn.lastRequest();
                    committedBytes = position;
                }
                scan.clear();
            }
        } catch (java.nio.file.NoSuchFileException absent) {
            return new Loaded(initial.messages(), initial.tools(), 0, null);
        }
        return new Loaded(List.copyOf(history), initial.tools(), committedBytes, lastRequest);
    }

    long append(long offset, int start, List<MessageItemPayload> delta, PromptMeasurement measurement, int limit) {
        try (var channel = FileChannel.open(journal(), StandardOpenOption.CREATE, StandardOpenOption.READ,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock == null) {
                throw new IOException("Session journal is busy");
            }
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw missing();
            }
            checkAppendPosition(channel, offset);
            channel.truncate(offset);
            channel.position(offset);
            try {
                writeRecord(Channels.newOutputStream(channel), new TurnRecord(start, delta, measurement), true, limit);
                channel.force(true);
                return channel.position();
            } catch (IOException | RuntimeException failure) {
                channel.truncate(offset);
                channel.force(true);
                throw failure;
            }
        } catch (IOException | com.google.gson.JsonIOException | OverlappingFileLockException failure) {
            throw storageFailure(failure);
        }
    }

    /** Serializes directly into the transaction. The owner closes the underlying file. */
    private static void writeRecord(OutputStream output, Object record, boolean newline, int limit) throws IOException {
        var bounded = new OutputStream() {
            int remaining = limit;

            @Override
            public void write(int value) throws IOException {
                reserve(1);
                output.write(value);
            }

            @Override
            public void write(byte[] data, int offset, int length) throws IOException {
                reserve(length);
                output.write(data, offset, length);
            }

            private void reserve(int count) {
                if (count > remaining) throw new LlmRequestRejectedException("LLM_SESSION_RECORD_TOO_LARGE");
                remaining -= count;
            }
        };
        try (var writer = new BufferedWriter(new OutputStreamWriter(bounded, StandardCharsets.UTF_8))) {
            JSON.toJson(record, writer);
            if (newline) writer.write('\n');
        }
    }

    private static void checkAppendPosition(FileChannel channel, long offset) throws IOException {
        long size = channel.size();
        if (size < offset) {
            throw new IOException("Missing committed session turn");
        }
        if (size > offset) {
            // Recover only an incomplete suffix. A complete line belongs to a newer writer.
            channel.position(offset);
            var buffer = ByteBuffer.allocate(8192);
            while (channel.read(buffer) > 0) {
                buffer.flip();
                while (buffer.hasRemaining()) {
                    if (buffer.get() == '\n') {
                        throw new IOException("Session journal has advanced");
                    }
                }
                buffer.clear();
            }
        }
    }

    private static LlmRequestRejectedException missing() {
        return new LlmRequestRejectedException("LLM_SESSION_NOT_FOUND", "LLM_SESSION_NOT_FOUND");
    }

    void save(List<MessageItemPayload> messages, List<LLMToolSpecPayload> tools, int limit) {
        try {
            Files.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), id.toString(), ".tmp");
            try {
                try (var output = Files.newOutputStream(temp)) {
                    writeRecord(output, new Snapshot(owner, id.toString(), messages, tools), false, limit);
                }
                try {
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException | com.google.gson.JsonIOException failure) {
            throw storageFailure(failure);
        }
    }

    private static LlmRequestRejectedException storageFailure(Exception failure) {
        var rejected = new LlmRequestRejectedException("LLM_SESSION_STORAGE_FAILED", "LLM_SESSION_STORAGE_FAILED");
        rejected.initCause(failure);
        return rejected;
    }

    record Snapshot(String owner, String sessionId, List<MessageItemPayload> messages, List<LLMToolSpecPayload> tools) {
        Snapshot {
            messages = messages == null ? null : List.copyOf(messages);
            tools = tools == null ? List.of() : List.copyOf(tools);
        }
    }
}
