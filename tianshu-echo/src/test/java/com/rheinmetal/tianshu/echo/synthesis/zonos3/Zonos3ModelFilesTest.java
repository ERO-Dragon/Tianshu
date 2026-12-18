package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Checks that "installed" means what the release says it means.
 *
 * <p>{@code lm.onnx} is 360 KB of graph whose weights live in a 769 MB {@code lm.onnx.data} beside it. A tree with the
 * graph and not the weights looks complete to any check that trusts a list of names, and the download can leave
 * exactly that behind — the failure then only appears when ONNX Runtime tries to open the graph. These cases pin the
 * manifest as the source of the file list.</p>
 *
 * <p>The fixture tree is built from hard links next to the build output, so it costs no disk and no copy time; a
 * filesystem that cannot link skips the case rather than pretending it passed.</p>
 */
class Zonos3ModelFilesTest {
    @TempDir
    Path tempDir;

    private Path scratch;

    @AfterEach
    void removeScratch() throws IOException {
        if (scratch == null || !Files.isDirectory(scratch)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(scratch)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                // Deleting a hard link removes the link, never the release the link points at.
                Files.deleteIfExists(path);
            }
        }
    }

    @Test
    void aGraphWithoutItsExternalWeightsIsIncomplete() throws Exception {
        Path modelDir = linkedModel(false);

        IOException incomplete = assertThrows(IOException.class, () -> Zonos3ModelFiles.resolve(modelDir));
        assertTrue(incomplete.getMessage().contains("lm.onnx.data"),
                "the missing weight file has to be named: " + incomplete.getMessage());
    }

    @Test
    void aCompleteTreeResolves() throws Exception {
        Path modelDir = linkedModel(true);

        Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelDir);
        assertTrue(Files.isRegularFile(files.lm()), "the graph link resolves");
        assertTrue(Files.isRegularFile(files.config()), "the checkpoint configuration link resolves");
    }

    @Test
    void requestValidationCanResolveTheAxisCatalogWithoutCheckingModelGraphs() throws Exception {
        Path modelDir = tempDir.resolve("model");
        Path steering = modelDir.resolve("steering");
        Files.createDirectories(steering);
        Path expected = steering.resolve(Zonos3ModelFiles.STEERING_CONTROLS);
        try (var fixture = Zonos3Fixtures.resource("controls-fixture.json")) {
            Files.copy(fixture, expected);
        }

        assertEquals(expected.toRealPath(), Zonos3ModelFiles.resolveSteeringControls(modelDir));
    }

    @Test
    void digestVerificationFailsOnADeclaredFileThatIsAbsent() throws Exception {
        Path release = release();
        scratch = Files.createTempDirectory(buildDirectory(), "zonos3-digest-");
        Path modelDir = scratch.resolve("digest-only");
        Files.createDirectories(modelDir.resolve("onnx"));
        // Only the manifest: every file it declares is absent, and none of them may be skipped.
        Files.createLink(modelDir.resolve("onnx").resolve("MODEL.json"),
                release.resolve("onnx").resolve("MODEL.json"));
        Zonos3ModelFiles files = new Zonos3ModelFiles(modelDir,
                modelDir.resolve("onnx").resolve("lm.onnx"),
                modelDir.resolve("onnx").resolve("codec_decoder.onnx"),
                modelDir.resolve("onnx").resolve("speaker.onnx"),
                modelDir.resolve("onnx").resolve("MODEL.json"),
                modelDir.resolve("assets").resolve("config.json"),
                modelDir.resolve("assets").resolve("tokenizer.json"));

        IOException failure = assertThrows(IOException.class, files::verifyDigests);
        assertTrue(failure.getMessage().contains("lm.onnx.data"), "a missing declared file is a failure: "
                + failure.getMessage());
    }

    /**
     * A model directory whose files are hard links to the release.
     *
     * @param includeWeights whether {@code lm.onnx.data} is part of the tree
     */
    private Path linkedModel(boolean includeWeights) throws IOException {
        Zonos3ModelFiles source = Zonos3ModelFiles.resolve(release());
        scratch = Files.createTempDirectory(buildDirectory(), "zonos3-model-");
        Path target = scratch.resolve("ZONOS3-Mini-ONNX-int4");
        Files.createDirectories(target.resolve("onnx"));
        Files.createDirectories(target.resolve("assets"));
        Files.createDirectories(target.resolve("steering"));

        List<String> onnx = new java.util.ArrayList<>(includeWeights
                ? List.of("lm.onnx", "lm.onnx.data", "codec_decoder.onnx", "speaker.onnx", "MODEL.json")
                : List.of("lm.onnx", "codec_decoder.onnx", "speaker.onnx", "MODEL.json"));
        if (includeWeights && Files.isRegularFile(source.modelDir().resolve("onnx")
                .resolve(Zonos3ModelFiles.STREAM_CODEC))) {
            onnx.add(Zonos3ModelFiles.STREAM_CODEC);
        }
        try {
            for (String name : onnx) {
                Files.createLink(target.resolve("onnx").resolve(name),
                        source.modelDir().resolve("onnx").resolve(name));
            }
            Files.createLink(target.resolve("assets").resolve("config.json"), source.config());
            Files.createLink(target.resolve("assets").resolve("tokenizer.json"), source.tokenizer());
            Files.createLink(target.resolve("steering").resolve("controls.json"),
                    source.steering("controls.json"));
            Files.createLink(target.resolve("steering").resolve("directions.npz"),
                    source.steering("directions.npz"));
            Files.createLink(target.resolve("assets").resolve("voices.json"),
                    source.voices("voices.json"));
            Files.createLink(target.resolve("assets").resolve("voices.safetensors"),
                    source.voices("voices.safetensors"));
        } catch (UnsupportedOperationException | IOException cannotLink) {
            assumeTrue(false, "this filesystem cannot hard-link the release: " + cannotLink);
        }
        return target;
    }

    /** The build output sits on the same volume as the downloaded release, which a link requires. */
    private static Path buildDirectory() throws IOException {
        Path build = Path.of("build");
        Files.createDirectories(build);
        return build;
    }

    private static Path release() {
        Path directory = Zonos3Fixtures.modelDirectory();
        assumeTrue(directory != null, "set -Dzonos3.model to the release directory to check completeness");
        return directory;
    }
}
