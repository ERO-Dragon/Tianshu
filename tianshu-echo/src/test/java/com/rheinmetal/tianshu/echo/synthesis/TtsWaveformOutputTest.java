package com.rheinmetal.tianshu.echo.synthesis;

import com.rheinmetal.tianshu.echo.runtime.TtsRequest;
import com.rheinmetal.tianshu.echo.runtime.TtsVoiceProfile;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class TtsWaveformOutputTest {
    private static final int RATE = 24000;

    @Test
    void tempoPreservesPitchDurationAndStreamingBoundaries() {
        float[] samples = new float[RATE + 73];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = (float) Math.sin(i * 220 * 2 * Math.PI / RATE);
        }
        for (float speed : new float[]{0.1f, 0.5f, 1f, 1.3f, 2f, 5f}) {
            byte[] pcm = render(samples, speed, samples.length);
            assertArrayEquals(pcm, render(samples, speed, 317));
            assertEquals(Math.round(samples.length / (double) speed) * 2, pcm.length);
            if (speed == 1f) assertArrayEquals(TtsPcm16AudioConverter.fromMonoFloat(samples), pcm);
            int crossings = 0;
            int end = pcm.length / 2 - RATE / 25;
            int start = RATE / 25;
            for (int i = start; i < end; i++) {
                if (pcm[i * 2 + 1] >= 0 && pcm[i * 2 - 1] < 0) crossings++;
            }
            assertEquals(220, crossings * (double) RATE / (end - start), 10);
        }
    }

    @Test
    void shortUtterancesFlushAndCancellationDiscardsPendingSamples() {
        assertEquals(20, render(new float[5], 0.5f, 1).length);
        var cancelled = new AtomicBoolean();
        var bytes = new ByteArrayOutputStream();
        var output = new TtsWaveformOutput(bytes::writeBytes, RATE, request(2f),
                TtsSynthesisMode.STREAMING, cancelled::get);
        output.write(new float[3000]);
        int delivered = bytes.size();
        assertTrue(delivered > 0);
        cancelled.set(true);
        output.finish();
        assertEquals(delivered, bytes.size());
    }

    private static byte[] render(float[] samples, float speed, int chunk) {
        var bytes = new ByteArrayOutputStream();
        var output = new TtsWaveformOutput(bytes::writeBytes, RATE, request(speed),
                TtsSynthesisMode.STREAMING, () -> false);
        for (int i = 0; i < samples.length; i += chunk) {
            output.write(Arrays.copyOfRange(samples, i, Math.min(i + chunk, samples.length)));
        }
        output.finish();
        return bytes.toByteArray();
    }

    private static TtsRequest request(float speed) {
        return new TtsRequest("tempo", "", "", "", "sample", null, null, null,
                new TtsVoiceProfile("", speed, 0, ""));
    }
}
