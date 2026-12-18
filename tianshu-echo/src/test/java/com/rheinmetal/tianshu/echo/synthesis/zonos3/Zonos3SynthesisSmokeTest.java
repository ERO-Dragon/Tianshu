package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Speaks a sentence end to end: prompt, generation, cut, decode and the output stage.
 *
 * <p>The parity tests pin each stage against the reference, and this one answers the question they cannot — does the
 * chain, assembled, produce audio that is neither empty nor silent. It is deliberately loose about what the voice
 * sounds like; that is what listening to the file is for, and {@code -Dzonos3.saveWav=<path>} writes it out.</p>
 */
class Zonos3SynthesisSmokeTest {
    private static final String SENTENCE = "Hello there, this is a test of the speech backend.";
    private static final long SEED = 1234L;
    private static final float MINIMUM_RMS = 1.0e-3f;

    @Test
    void speaksASentenceIntoAudiblePcm() throws Exception {
        Path modelDir = Zonos3Fixtures.modelDirectory();
        assumeTrue(modelDir != null, "set -Dzonos3.model to the release directory to synthesize");

        Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelDir);
        Zonos3Config config = Zonos3Fixtures.config(files);
        Zonos3Tokenizer tokenizer = Zonos3Tokenizer.load(files.tokenizer());
        Zonos3Steering steering = Zonos3Steering.load(config,
                files.steering("controls.json"), files.steering("directions.npz"),
                config.samplingRate() / (double) config.codec().hop());

        try (Zonos3ModelRuntime runtime = Zonos3ModelRuntime.open(files, 4);
             Zonos3Synthesizer synthesizer = new Zonos3Synthesizer(runtime, config, tokenizer, steering)) {

            float[] clip = Zonos3Fixtures.floats("speaker-wave-24k.f32");
            float[] speaker = synthesizer.embedSpeaker(clip, 24000);
            assertTrue(speaker.length == config.lm().speakerDimension(), "the speaker vector has the expected size");

            Zonos3Synthesizer.Output plain = synthesizer.synthesize(
                    new Zonos3Synthesizer.Request(SENTENCE, speaker, Map.of(), 1.0, SEED, 0), () -> false);
            assertAudible(plain, "plain request");

            // The voice-control path has to survive a request that actually steers the delivery.
            Zonos3Synthesizer.Output steered = synthesizer.synthesize(
                    new Zonos3Synthesizer.Request(SENTENCE, speaker, Map.of("pace", 1.0f), 1.0, SEED, 0),
                    () -> false);
            assertAudible(steered, "steered request");

            String saveWav = System.getProperty("zonos3.saveWav", System.getenv().getOrDefault("ZONOS3_SAVE_WAV", ""));
            if (!saveWav.isBlank()) {
                writeWav(Path.of(saveWav), steered.pcm(), steered.sampleRate());
            }
        }
    }

    private static void assertAudible(Zonos3Synthesizer.Output output, String what) {
        assertTrue(output.sampleRate() > 0, what + ": the sample rate is known");
        assertTrue(output.pcm().length > 0, what + ": produced no audio");
        double seconds = output.pcm().length / (double) output.sampleRate();
        assertTrue(seconds > 0.3 && seconds < 30.0, what + ": " + seconds + "s of audio is not a sentence");

        double energy = 0.0;
        for (float sample : output.pcm()) {
            assertTrue(Float.isFinite(sample), what + ": produced a non-finite sample");
            energy += (double) sample * sample;
        }
        float rms = (float) Math.sqrt(energy / output.pcm().length);
        assertTrue(rms >= MINIMUM_RMS, what + ": the audio is silent (rms " + rms + ")");
    }

    private static void writeWav(Path path, float[] samples, int sampleRate) throws Exception {
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        byte[] pcm = new byte[samples.length * 2];
        for (int index = 0; index < samples.length; index++) {
            float clamped = Math.max(-1.0f, Math.min(1.0f, samples[index]));
            short value = (short) Math.round(clamped * 32767.0f);
            pcm[2 * index] = (byte) (value & 0xFF);
            pcm[2 * index + 1] = (byte) ((value >> 8) & 0xFF);
        }
        try (javax.sound.sampled.AudioInputStream stream = new javax.sound.sampled.AudioInputStream(
                new java.io.ByteArrayInputStream(pcm),
                new javax.sound.sampled.AudioFormat(sampleRate, 16, 1, true, false), samples.length)) {
            javax.sound.sampled.AudioSystem.write(stream, javax.sound.sampled.AudioFileFormat.Type.WAVE,
                    path.toFile());
        }
    }
}
