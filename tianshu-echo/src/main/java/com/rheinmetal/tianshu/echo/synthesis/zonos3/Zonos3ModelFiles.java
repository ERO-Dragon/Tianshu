package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** The release layout and the checks shared by installation, model selection and inference. */
public record Zonos3ModelFiles(
        Path modelDir,
        Path lm,
        Path codec,
        Path speaker,
        Path manifest,
        Path config,
        Path tokenizer
) {
    private static final String ONNX_DIR = "onnx";
    private static final String ASSETS_DIR = "assets";
    private static final String STEERING_DIR = "steering";
    public static final String LM = "lm.onnx";
    public static final String CODEC = "codec_decoder.onnx";
    public static final String STREAM_CODEC = "codec_stream.onnx";
    public static final String SPEAKER = "speaker.onnx";
    public static final String MANIFEST = "MODEL.json";
    public static final String CONFIG = "config.json";
    public static final String TOKENIZER = "tokenizer.json";
    public static final String VOICES_TENSORS = "voices.safetensors";
    public static final String VOICES_INDEX = "voices.json";
    public static final String STEERING_CONTROLS = "controls.json";
    public static final String STEERING_DIRECTIONS = "directions.npz";

    // This release stores the LM weights outside its graph. Omitting that entry must fail even if the file exists.
    private static final Set<String> REQUIRED_ONNX = Set.of(LM, LM + ".data", CODEC, SPEAKER);
    private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9_.-]*");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");

    private record Artifact(Path path, long bytes, String digest) {
    }

    public Zonos3ModelFiles {
        if (modelDir == null) {
            throw new IllegalArgumentException("model directory must not be null");
        }
        modelDir = modelDir.toAbsolutePath().normalize();
        lm = expected(modelDir, ONNX_DIR, LM, lm);
        codec = expected(modelDir, ONNX_DIR, CODEC, codec);
        speaker = expected(modelDir, ONNX_DIR, SPEAKER, speaker);
        manifest = expected(modelDir, ONNX_DIR, MANIFEST, manifest);
        config = expected(modelDir, ASSETS_DIR, CONFIG, config);
        tokenizer = expected(modelDir, ASSETS_DIR, TOKENIZER, tokenizer);
    }

    private static Path expected(Path root, String directory, String name, Path supplied) {
        Path path = root.resolve(directory).resolve(name);
        if (supplied == null || !path.equals(supplied.toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("unexpected ZONOS3 path for " + name + ": " + supplied);
        }
        return path;
    }

    public static Zonos3ModelFiles resolve(Path modelDir) throws IOException {
        if (modelDir == null || !Files.isDirectory(modelDir)) {
            throw new IOException("ZONOS3 model directory is missing: " + modelDir);
        }
        Path onnx = modelDir.resolve(ONNX_DIR);
        Path assets = modelDir.resolve(ASSETS_DIR);
        Zonos3ModelFiles files = new Zonos3ModelFiles(modelDir,
                onnx.resolve(LM), onnx.resolve(CODEC), onnx.resolve(SPEAKER), onnx.resolve(MANIFEST),
                assets.resolve(CONFIG), assets.resolve(TOKENIZER));
        files.requirePresent();
        return files;
    }

    /** Resolves only the small axis catalog needed to validate a request, without rechecking every model artifact. */
    public static Path resolveSteeringControls(Path modelDir) throws IOException {
        if (modelDir == null || !Files.isDirectory(modelDir)) {
            throw new IOException("ZONOS3 model directory is missing: " + modelDir);
        }
        Path root = modelDir.toRealPath();
        Path steeringDirectory = modelDir.resolve(STEERING_DIR);
        Path realSteeringDirectory = steeringDirectory.toRealPath();
        if (!realSteeringDirectory.startsWith(root) || !Files.isDirectory(realSteeringDirectory)) {
            throw new IOException("ZONOS3 steering directory is outside its release directory: " + steeringDirectory);
        }
        Path controls = steeringDirectory.resolve(STEERING_CONTROLS);
        if (!Files.isRegularFile(controls)) {
            throw new IOException("ZONOS3 steering controls are missing: " + controls);
        }
        Path realControls = controls.toRealPath();
        if (!realControls.startsWith(realSteeringDirectory) || !realControls.getParent().equals(realSteeringDirectory)) {
            throw new IOException("ZONOS3 steering controls are outside their release directory: " + controls);
        }
        return realControls;
    }

    public Path steering(String name) {
        return namedFile(STEERING_DIR, name);
    }

    public Path voices(String name) {
        return namedFile(ASSETS_DIR, name);
    }

    private Path namedFile(String directory, String name) {
        if (name == null || !FILE_NAME.matcher(name).matches() || name.endsWith(".")) {
            throw new IllegalArgumentException("expected a model file name: " + name);
        }
        return modelDir.resolve(directory).resolve(name);
    }

    /** Fast enough for the settings page. Only the small release manifest is read. */
    public void requirePresent() throws IOException {
        checkedArtifacts();
    }

    /** The companion graph reads its weights from the standalone decoder. Only load a declared graph. */
    Path decoderForInference() throws IOException {
        Path streaming = modelDir.resolve(ONNX_DIR).resolve(STREAM_CODEC);
        return checkedArtifacts().stream().anyMatch(file -> file.path().equals(streaming)) ? streaming : codec;
    }

    private List<Artifact> checkedArtifacts() throws IOException {
        Path root = modelDir.toRealPath();
        if (size(root, manifest) == 0) {
            throw new IOException("ZONOS3 manifest is missing or empty: " + manifest);
        }
        List<Artifact> artifacts = readManifest();
        List<String> problems = new ArrayList<>();
        for (Path path : List.of(config, tokenizer, voices(VOICES_INDEX), voices(VOICES_TENSORS),
                steering(STEERING_CONTROLS), steering(STEERING_DIRECTIONS))) {
            if (size(root, path) == 0) {
                problems.add(modelDir.relativize(path) + " is missing or empty");
            }
        }
        for (Artifact artifact : artifacts) {
            Path path = artifact.path();
            if (size(root, path) != artifact.bytes()) {
                problems.add(modelDir.relativize(path) + " is missing or has the wrong size");
            }
        }
        if (!problems.isEmpty()) {
            throw new IOException("ZONOS3 model is incomplete: " + problems);
        }
        return artifacts;
    }

    private static long size(Path root, Path path) throws IOException {
        if (!Files.isRegularFile(path)) {
            return 0;
        }
        // Check the real parent too, as a model subdirectory or an individual file may be a link.
        Path realPath = path.toRealPath();
        if (!realPath.startsWith(root)
                || !realPath.getParent().equals(root.resolve(path.getParent().getFileName()).toRealPath())) {
            throw new IOException("model file is outside its release directory: " + path);
        }
        return Files.size(path);
    }

    private List<Artifact> readManifest() throws IOException {
        try (Reader reader = Files.newBufferedReader(manifest, StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            JsonElement section = root.get("files");
            if (section == null || !section.isJsonObject()) {
                throw new IOException("MODEL.json has no 'files' object");
            }
            JsonObject files = section.getAsJsonObject();
            for (String name : REQUIRED_ONNX) {
                if (!files.has(name)) {
                    throw new IOException("MODEL.json omits " + name);
                }
            }
            List<Artifact> artifacts = new ArrayList<>();
            long total = 0;
            for (var entry : files.entrySet()) {
                String name = entry.getKey();
                Path path = namedFile(ONNX_DIR, name);
                JsonObject file = entry.getValue().getAsJsonObject();
                JsonElement digest = file.get("sha256");
                if (digest == null || !digest.isJsonPrimitive() || !digest.getAsJsonPrimitive().isString()
                        || !SHA256.matcher(digest.getAsString()).matches()) {
                    throw new IOException("invalid or missing sha256 for " + name);
                }
                long bytes = byteCount(file.get("bytes"), name);
                total = Math.addExact(total, bytes);
                artifacts.add(new Artifact(path, bytes, digest.getAsString()));
            }
            if (root.has("total_bytes") && byteCount(root.get("total_bytes"), "total_bytes") != total) {
                throw new IOException("MODEL.json total_bytes differs from its files");
            }
            return artifacts;
        } catch (RuntimeException malformed) {
            throw new IOException("invalid ZONOS3 manifest " + manifest + ": " + malformed.getMessage(), malformed);
        }
    }

    private static long byteCount(JsonElement value, String name) throws IOException {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IOException("missing byte count for " + name);
        }
        long size = value.getAsBigDecimal().longValueExact();
        if (size <= 0) {
            throw new IOException("invalid byte count for " + name);
        }
        return size;
    }

    /** Recheck the current manifest and lengths before streaming any large files. */
    public void verifyDigests() throws IOException {
        List<Artifact> artifacts = checkedArtifacts();
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
        byte[] buffer = new byte[1 << 20];
        for (Artifact artifact : artifacts) {
            try (InputStream stream = Files.newInputStream(artifact.path())) {
                for (int read; (read = stream.read(buffer)) != -1; ) {
                    digest.update(buffer, 0, read);
                }
            }
            String actual = HexFormat.of().formatHex(digest.digest());
            if (!artifact.digest().equalsIgnoreCase(actual)) {
                throw new IOException("ZONOS3 sha256 mismatch: " + artifact.path());
            }
        }
    }
}
