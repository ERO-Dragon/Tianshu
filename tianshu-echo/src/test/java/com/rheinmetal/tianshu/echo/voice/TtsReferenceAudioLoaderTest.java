package com.rheinmetal.tianshu.echo.voice;

import org.junit.jupiter.api.Test;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsReferenceAudioLoaderTest {

    @Test
    void unknownLengthInputStopsAtTheReferenceAudioLimit() throws Exception {
        AudioFormat format = new AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                24_000.0f,
                16,
                1,
                2,
                24_000.0f,
                false
        );
        int frameCount = 24_000 * 90;
        ByteArrayInputStream pcm = new ByteArrayInputStream(new byte[frameCount * format.getFrameSize()]);

        try (AudioInputStream input = new AudioInputStream(pcm, format, AudioSystem.NOT_SPECIFIED)) {
            assertThrows(IOException.class, () -> TtsReferenceAudioLoader.readMono(input, () -> false));
            assertTrue(pcm.available() > 0, "the reader must detect the limit without consuming the whole stream");
        }
    }

    @Test
    void highSampleRateInputStopsBeforeFloatBufferCopiesExceedTheirBudget() throws Exception {
        AudioFormat format = new AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                192_000.0f,
                16,
                1,
                2,
                192_000.0f,
                false
        );
        int frameCount = 6_000_000;
        ByteArrayInputStream pcm = new ByteArrayInputStream(new byte[frameCount * format.getFrameSize()]);

        try (AudioInputStream input = new AudioInputStream(pcm, format, AudioSystem.NOT_SPECIFIED)) {
            IOException failure = assertThrows(IOException.class,
                    () -> TtsReferenceAudioLoader.readMono(input, () -> false));
            assertTrue(failure.getMessage().contains("decoded float-buffer"));
            assertTrue(pcm.available() > 0, "the reader must stop when the decoded buffer budget is reached");
        }
    }
}
