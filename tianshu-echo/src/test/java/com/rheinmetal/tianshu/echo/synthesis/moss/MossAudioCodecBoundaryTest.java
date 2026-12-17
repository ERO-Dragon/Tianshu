package com.rheinmetal.tianshu.echo.synthesis.moss;

import org.junit.jupiter.api.Test;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MossAudioCodecBoundaryTest {
    private static final Path SERVICE_SOURCE = Path.of(
            "src/main/java/com/rheinmetal/tianshu/echo/synthesis/moss/MossTtsService.java"
    );
    private static final Path CODEC_SOURCE = Path.of(
            "src/main/java/com/rheinmetal/tianshu/echo/synthesis/moss/MossAudioCodec.java"
    );

    @Test
    void serviceDelegatesPromptEncodingAndAudioDecodingToCodec() throws Exception {
        Field[] fields = MossTtsService.class.getDeclaredFields();
        String source = Files.readString(SERVICE_SOURCE, StandardCharsets.UTF_8);

        assertTrue(Arrays.stream(fields).anyMatch(field -> field.getType() == MossAudioCodec.class));
        assertFalse(source.contains("StreamingCodecDecoder"));
        assertFalse(source.contains("createStreamingDecodeState("));
        assertFalse(source.contains("codec_decode_step"));
    }

    @Test
    void streamingDecoderAcceptsThePipelineChosenFrameBatch() throws Exception {
        String source = Files.readString(CODEC_SOURCE, StandardCharsets.UTF_8);

        assertTrue(Arrays.stream(MossAudioCodec.StreamingDecoder.class.getDeclaredMethods())
                .anyMatch(method -> method.getName().equals("decodeFrames")
                        && Arrays.equals(method.getParameterTypes(), new Class<?>[]{List.class})));
        assertFalse(source.contains("STREAMING_DECODE_CHUNK_FRAMES"));
    }

    @Test
    void channelChunksMergeInOrderWithoutDroppingFirstSamples() {
        float[][] merged = MossAudioCodec.mergeChannelChunks(List.of(
                new float[][]{{1.0f, 2.0f}, {10.0f, 20.0f}},
                new float[][]{{3.0f}, {30.0f}}
        ));

        assertArrayEquals(new float[]{1.0f, 2.0f, 3.0f}, merged[0]);
        assertArrayEquals(new float[]{10.0f, 20.0f, 30.0f}, merged[1]);
    }

    @Test
    void fullAudioDecodeStopsAtCancellationAndDoesNotReturnPartialChunks() {
        AtomicBoolean cancelled = new AtomicBoolean();
        AtomicInteger decodedWindows = new AtomicInteger();

        CancellationException failure = assertThrows(
                CancellationException.class,
                () -> MossAudioCodec.decodeFullAudioWindows(
                        frames(17),
                        cancelled::get,
                        window -> {
                            decodedWindows.incrementAndGet();
                            cancelled.set(true);
                            return new MossTtsService.DecodeResult(new float[][]{{1.0f}}, 1);
                        }
                )
        );

        assertEquals("TTS_MOSS_AUDIO_DECODE_CANCELLED", failure.getMessage());
        assertEquals(1, decodedWindows.get());
    }

    @Test
    void referencePcmIsMappedDirectlyIntoCodecChannels() throws Exception {
        AudioFormat format = new AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                16_000.0f,
                16,
                2,
                4,
                16_000.0f,
                false
        );
        byte[] pcm = new byte[]{0x00, 0x40, 0x00, 0x20, 0x00, (byte) 0xC0, 0x00, (byte) 0xE0};

        try (AudioInputStream stream = new AudioInputStream(new ByteArrayInputStream(pcm), format, 2)) {
            MossAudioCodec.DecodedWav decoded = MossAudioCodec.readWavAsFloatChannels(stream, 2);

            assertEquals(16_000, decoded.sampleRate());
            assertArrayEquals(new float[]{0.5f, -0.5f}, decoded.channels()[0]);
            assertArrayEquals(new float[]{0.25f, -0.25f}, decoded.channels()[1]);
        }
    }

    @Test
    void referencePcmRejectsAudioLongerThanTheCodecWindowWithoutReadingItAll() throws Exception {
        AudioFormat format = new AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                16_000.0f,
                16,
                1,
                2,
                16_000.0f,
                false
        );
        int frameCount = 16_000 * 30 + 1;
        byte[] pcm = new byte[frameCount * format.getFrameSize()];

        try (AudioInputStream stream = new AudioInputStream(new ByteArrayInputStream(pcm), format, frameCount)) {
            IOException failure = assertThrows(
                    IOException.class,
                    () -> MossAudioCodec.readWavAsFloatChannels(stream, 1)
            );
            assertTrue(failure.getMessage().contains("30-second"));
        }
    }

    @Test
    void referencePcmAppliesTheSourceByteLimitBeforeReading() throws Exception {
        AudioFormat format = new AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                2_000_000.0f,
                16,
                8,
                16,
                2_000_000.0f,
                false
        );
        long frameCount = 64L * 1024 * 1024 / format.getFrameSize() + 1;

        try (AudioInputStream stream = new AudioInputStream(
                new ByteArrayInputStream(new byte[0]), format, frameCount)) {
            IOException failure = assertThrows(
                    IOException.class,
                    () -> MossAudioCodec.readWavAsFloatChannels(stream, 1)
            );
            assertTrue(failure.getMessage().contains("64 MiB source PCM"));
        }
    }

    @Test
    void referencePcmAppliesTheDecodedBufferLimitBeforeAllocatingChannels() throws Exception {
        AudioFormat format = new AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                48_000.0f,
                16,
                1,
                2,
                48_000.0f,
                false
        );
        int frameCount = 50_000;
        byte[] pcm = new byte[frameCount * format.getFrameSize()];

        try (AudioInputStream stream = new AudioInputStream(new ByteArrayInputStream(pcm), format, frameCount)) {
            IOException failure = assertThrows(
                    IOException.class,
                    () -> MossAudioCodec.readWavAsFloatChannels(stream, 128)
            );
            assertTrue(failure.getMessage().contains("decoded float-buffer"));
        }
    }

    @Test
    void referencePcmRejectsUnknownLengthAtTheFirstFrameBeyondItsLimit() throws Exception {
        AudioFormat format = new AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                16_000.0f,
                16,
                1,
                2,
                16_000.0f,
                false
        );
        int frameCount = 16_000 * 40;
        ByteArrayInputStream pcm = new ByteArrayInputStream(new byte[frameCount * format.getFrameSize()]);

        try (AudioInputStream stream = new AudioInputStream(pcm, format, AudioSystem.NOT_SPECIFIED)) {
            IOException failure = assertThrows(
                    IOException.class,
                    () -> MossAudioCodec.readWavAsFloatChannels(stream, 1)
            );

            assertTrue(failure.getMessage().contains("30-second"));
            assertTrue(pcm.available() > 0, "the reader must stop once it observes the first excess frame");
        }
    }

    @Test
    void referencePcmChecksCancellationWhileConvertingFrames() throws Exception {
        AudioFormat format = new AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                16_000.0f,
                16,
                1,
                2,
                16_000.0f,
                false
        );
        AtomicInteger checks = new AtomicInteger();
        byte[] pcm = new byte[16_000 * 2];

        try (AudioInputStream stream = new AudioInputStream(
                new ByteArrayInputStream(pcm), format, AudioSystem.NOT_SPECIFIED)) {
            assertThrows(CancellationException.class,
                    () -> MossAudioCodec.readWavAsFloatChannels(stream, 1,
                            () -> checks.incrementAndGet() >= 3));
        }
    }

    @Test
    void referencePcmRejectsAReadThatMakesNoProgress() {
        AudioFormat format = new AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                16_000.0f,
                16,
                1,
                2,
                16_000.0f,
                false
        );
        byte[] pcm = new byte[]{0x00, 0x40, 0x00, 0x20};
        AudioInputStream stream = new AudioInputStream(new ByteArrayInputStream(pcm), format, 2) {
            private boolean returnNoProgress = true;

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                if (returnNoProgress) {
                    returnNoProgress = false;
                    return 0;
                }
                return super.read(buffer, offset, length);
            }
        };

        assertThrows(IOException.class, () -> MossAudioCodec.readWavAsFloatChannels(stream, 1));
    }

    private static List<List<Integer>> frames(int count) {
        return java.util.stream.IntStream.range(0, count)
                .mapToObj(index -> List.of(index))
                .toList();
    }
}
