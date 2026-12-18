package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * The files a ZONOS3 model directory must provide, and their published digests.
 *
 * <p>The graphs are separate ONNX files and the release ships a {@code MODEL.json} that records a SHA-256 per file.
 * Verifying it is what turns "the download finished" into "the model is the one we published": a truncated LFS
 * transfer produces a file of the right name and the wrong bytes, which only a digest catches.</p>
 *
 * <p>Only the three graphs, the checkpoint's {@code config.json} and the tokenizer are required to run; a model without
 * the steering tables simply has no voice control, which {@link Zonos3Steering} decides on its own.</p>
 */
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
    public static final String SPEAKER = "speaker.onnx";
    public static final String MANIFEST = "MODEL.json";
    public static final String CONFIG = "config.json";
    public static final String TOKENIZER = "tokenizer.json";
    /** The built-in voices: the index names them, the safetensors file carries their embedding and codes. */
    public static final String VOICES_TENSORS = "voices.safetensors";
    public static final String VOICES_INDEX = "voices.json";
    /** The voice-control tables: without them every slider in the panel is a control that does nothing. */
    public static final String STEERING_CONTROLS = "controls.json";
    public static final String STEERING_DIRECTIONS = "directions.npz";

    public Zonos3ModelFiles {
        modelDir = modelDir.toAbsolutePath().normalize();
    }

    public static Zonos3ModelFiles resolve(Path modelDir) throws IOException {
        if (modelDir == null || !Files.isDirectory(modelDir)) {
            throw new IOException("ZONOS3 model directory is missing: " + modelDir);
        }
        Path onnx = modelDir.resolve(ONNX_DIR);
        Path assets = modelDir.resolve(ASSETS_DIR);
        Zonos3ModelFiles files = new Zonos3ModelFiles(
                modelDir,
                onnx.resolve(LM),
                onnx.resolve(CODEC),
                onnx.resolve(SPEAKER),
                onnx.resolve(MANIFEST),
                assets.resolve(CONFIG),
                assets.resolve(TOKENIZER)
        );
        files.requirePresent();
        return files;
    }

    /**
     * Fails with every missing file in one message, so a broken download is not reported one restart at a time.
     *
     * <p>The manifest decides the list, not this class: {@code lm.onnx} keeps its weights in a 769 MB external
     * {@code lm.onnx.data} beside it, and a tree that has the graph but not the weights still names a complete
     * model if only the files this class knows about by name are checked. The download can leave exactly that
     * behind, and the failure would only surface when ONNX Runtime tried to open the graph.</p>
     */
    public void requirePresent() throws IOException {
        List<String> missing = new ArrayList<>();
        for (Path path : List.of(lm, codec, speaker, manifest, config, tokenizer)) {
            if (!Files.isRegularFile(path)) {
                missing.add(modelDir.relativize(path).toString());
            }
        }
        for (String name : List.of(STEERING_CONTROLS, STEERING_DIRECTIONS)) {
            if (!Files.isRegularFile(steering(name))) {
                missing.add(STEERING_DIR + "/" + name);
            }
        }
        for (String name : List.of(VOICES_TENSORS, VOICES_INDEX)) {
            if (!Files.isRegularFile(voices(name))) {
                missing.add(ASSETS_DIR + "/" + name);
            }
        }
        // Readable only once the manifest itself is there; the list it carries is checked even when something else is
        // already missing, so one report names everything that is absent.
        if (Files.isRegularFile(manifest)) {
            for (String name : manifestFiles().keySet()) {
                if (!Files.isRegularFile(modelDir.resolve(ONNX_DIR).resolve(name))) {
                    missing.add(ONNX_DIR + "/" + name);
                }
            }
        }
        if (!missing.isEmpty()) {
            throw new IOException("ZONOS3 model is incomplete, missing " + missing + " under " + modelDir);
        }
    }

    /** The steering tables {@code controls.json} and {@code directions.npz}, which a model without voice control omits. */
    public Path steering(String name) {
        return modelDir.resolve(STEERING_DIR).resolve(name);
    }

    /** A file under {@code assets/}: the built-in voice index and its tensors live there beside the configuration. */
    public Path voices(String name) {
        return modelDir.resolve(ASSETS_DIR).resolve(name);
    }

    /**
     * Compares every file recorded in {@code MODEL.json} against its published digest.
     *
     * <p>A declared file that is absent is a failure, not a skip: skipping is what let a graph without its external
     * weights pass as a verified model.</p>
     */
    public void verifyDigests() throws IOException {
        JsonObject files = manifestFiles();
        List<String> mismatches = new ArrayList<>();
        for (String name : files.keySet()) {
            Path path = modelDir.resolve(ONNX_DIR).resolve(name);
            JsonObject entry = files.getAsJsonObject(name);
            if (!Files.isRegularFile(path)) {
                mismatches.add(name + " is missing");
                continue;
            }
            if (!entry.has("sha256")) {
                continue;
            }
            String expected = entry.get("sha256").getAsString();
            String actual = sha256(path);
            if (!expected.equalsIgnoreCase(actual)) {
                mismatches.add(name + " expected " + expected.substring(0, 12) + ", got " + actual.substring(0, 12));
            }
        }
        if (!mismatches.isEmpty()) {
            throw new IOException("ZONOS3 model does not match the release: " + mismatches);
        }
    }

    /** The manifest's {@code files} object: every file the release declares, keyed by its name inside {@code onnx/}. */
    private JsonObject manifestFiles() throws IOException {
        JsonObject root;
        try (InputStream stream = Files.newInputStream(manifest);
             InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            root = new Gson().fromJson(reader, JsonObject.class);
        }
        if (root == null || !root.has("files") || !root.get("files").isJsonObject()) {
            throw new IOException("MODEL.json has no 'files' section: " + manifest);
        }
        return root.getAsJsonObject("files");
    }

    private static String sha256(Path path) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
        byte[] buffer = new byte[1 << 20];
        try (InputStream stream = Files.newInputStream(path)) {
            for (int read; (read = stream.read(buffer)) > 0; ) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
