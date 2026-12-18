package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import org.junit.jupiter.api.Test;

import com.rheinmetal.tianshu.echo.voice.TtsReferenceAudio;
import com.rheinmetal.tianshu.echo.voice.TtsReferenceAudioLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

        Zonos3ModelRuntime runtime = Zonos3ModelRuntime.open(files, 4);
        try (runtime; Zonos3Synthesizer synthesizer = new Zonos3Synthesizer(runtime, config, tokenizer, steering)) {

            // A real recording, not a synthetic fixture: the model answers a nonsense embedding with near-silence, and
            // the reference implementation does exactly the same, so only speech can stand in for a player's clip.
            Path recording = files.modelDir().resolve("assets").resolve("sample-en.wav");
            float[] speaker;
            if (Files.isRegularFile(recording)) {
                TtsReferenceAudio clip = new TtsReferenceAudioLoader().loadMono(recording, () -> false);
                speaker = synthesizer.embedSpeaker(clip.samples(), clip.sampleRate());
            } else {
                speaker = synthesizer.embedSpeaker(Zonos3Fixtures.floats("speaker-wave-24k.f32"), 24000);
            }
            assertTrue(speaker.length == config.lm().speakerDimension(), "the speaker vector has the expected size");

            Zonos3Synthesizer.Output plain = synthesizer.synthesize(
                    new Zonos3Synthesizer.Request(SENTENCE, speaker, Map.of(), 1.0, SEED, 0), () -> false);
            assertAudible(plain, "plain request");

            // Same seed, same text, only the clip differs: if the speaker row really conditions the model the two
            // takes must diverge, and if it was dropped the sampler would replay the identical sequence.
            Zonos3Synthesizer.Output unconditioned = synthesizer.synthesize(
                    new Zonos3Synthesizer.Request(SENTENCE, null, Map.of(), 1.0, SEED, 0), () -> false);
            assertAudible(unconditioned, "request without a clip");
            assertFalse(Arrays.equals(plain.pcm(), unconditioned.pcm()),
                    "the reference clip has to change what is generated, not just be accepted");

            // The voice-control path has to survive a request that actually steers the delivery.
            Zonos3Synthesizer.Output steered = synthesizer.synthesize(
                    new Zonos3Synthesizer.Request(SENTENCE, speaker, Map.of("pace", 1.0f), 1.0, SEED, 0),
                    () -> false);
            assertAudible(steered, "steered request");
            assertFalse(Arrays.equals(plain.pcm(), steered.pcm()),
                    "a control has to change what is generated");

            // Keep the codes-only reference as a baseline for the built-in voice.
            Zonos3Voices voices = Zonos3Voices.load(files.voices("voices.json"), files.voices("voices.safetensors"));
            Zonos3Voices.Voice builtIn = voices.find("Savannah");
            assertNotNull(builtIn, "the release ships a voice called Savannah");
            Zonos3Synthesizer.Output byName = synthesizer.synthesize(
                    new Zonos3Synthesizer.Request(SENTENCE, null, Map.of(), 1.0, SEED, 0, builtIn.codes()),
                    () -> false);
            assertAudible(byName, "built-in voice");
            // The release measures 0.036 for this same voice, so anything an order of magnitude below it means the
            // reference prefix was not used after all — the failure this case exists to catch.
            assertTrue(rmsOf(byName.pcm()) >= 1.0e-2f,
                    "the built-in voice has to sound like itself, rms " + rmsOf(byName.pcm()));
            assertFalse(Arrays.equals(byName.pcm(), unconditioned.pcm()),
                    "the reference codes have to change what is generated");

            Zonos3Synthesizer.Output neutral = synthesizer.synthesize(
                    new Zonos3Synthesizer.Request(SENTENCE, builtIn.embedding(), Map.of(), 1.0, SEED, 0,
                            builtIn.codes()), () -> false);
            assertAudible(neutral, "built-in voice with its speaker embedding and codes");
            assertTrue(neutral.ignoredControls().isEmpty());
            Zonos3Synthesizer.Output pitched = synthesizer.synthesize(
                    new Zonos3Synthesizer.Request(SENTENCE, builtIn.embedding(), Map.of("pitch", 1.5f),
                            1.0, SEED, 0, builtIn.codes()), () -> false);
            assertAudible(pitched, "built-in voice with pitch control");
            assertTrue(pitched.ignoredControls().isEmpty(), "the built-in voice must accept identity controls");
            assertFalse(Arrays.equals(neutral.pcm(), pitched.pcm()),
                    "changing only pitch must affect the built-in voice");

            String saveWav = System.getProperty("zonos3.saveWav", System.getenv().getOrDefault("ZONOS3_SAVE_WAV", ""));
            if (!saveWav.isBlank()) {
                writeWav(Path.of(saveWav), steered.pcm(), steered.sampleRate());
            }
        }
        assertFalse(runtime.isOpen());
        assertThrows(IllegalStateException.class, () -> runtime.session(Zonos3ModelRuntime.Graph.LM));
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

    private static float rmsOf(float[] pcm) {
        double energy = 0.0;
        for (float sample : pcm) {
            energy += (double) sample * sample;
        }
        return (float) Math.sqrt(energy / pcm.length);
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
