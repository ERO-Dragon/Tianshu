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
    public static final String LM = "lm.onnx";
    public static final String CODEC = "codec_decoder.onnx";
    public static final String SPEAKER = "speaker.onnx";
    public static final String MANIFEST = "MODEL.json";
    public static final String CONFIG = "config.json";
    public static final String TOKENIZER = "tokenizer.json";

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

    /** Fails with every missing file in one message, so a broken download is not reported one restart at a time. */
    public void requirePresent() throws IOException {
        List<String> missing = new ArrayList<>();
        for (Path path : List.of(lm, codec, speaker, manifest, config, tokenizer)) {
            if (!Files.isRegularFile(path)) {
                missing.add(modelDir.relativize(path).toString());
            }
        }
        if (!missing.isEmpty()) {
            throw new IOException("ZONOS3 model is incomplete, missing " + missing + " under " + modelDir);
        }
    }

    /** The steering tables {@code controls.json} and {@code directions.npz}, which a model without voice control omits. */
    public Path steering(String name) {
        return modelDir.resolve("steering").resolve(name);
    }

    /**
     * Compares every file recorded in {@code MODEL.json} against its published digest.
     *
     * <p>Entries whose file is absent are skipped: the manifest describes the whole release, and a caller may be
     * validating a partial tree (for example a test that only ships the codec).</p>
     */
    public void verifyDigests() throws IOException {
        JsonObject files;
        try (InputStream stream = Files.newInputStream(manifest);
             InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            JsonObject root = new Gson().fromJson(reader, JsonObject.class);
            files = root.has("files") ? root.getAsJsonObject("files") : null;
        }
        if (files == null) {
            throw new IOException("MODEL.json has no 'files' section: " + manifest);
        }
        List<String> mismatches = new ArrayList<>();
        for (String name : files.keySet()) {
            Path path = modelDir.resolve(ONNX_DIR).resolve(name);
            if (!Files.isRegularFile(path)) {
                continue;
            }
            JsonObject entry = files.getAsJsonObject(name);
            if (!entry.has("sha256")) {
                continue;
            }
            String expected = entry.get("sha256").getAsString();
            String actual = sha256(path);
            if (!expected.equalsIgnoreCase(actual)) {
                mismatches.add(name + " expected " + expected.substring(0, 12) + "… got " + actual.substring(0, 12) + "…");
            }
        }
        if (!mismatches.isEmpty()) {
            throw new IOException("ZONOS3 model digests do not match the release: " + mismatches);
        }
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
