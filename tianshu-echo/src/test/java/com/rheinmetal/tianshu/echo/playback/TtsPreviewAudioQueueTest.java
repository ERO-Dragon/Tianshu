package com.rheinmetal.tianshu.echo.playback;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsPreviewAudioQueueTest {
    @Test
    void preservesFifoAndFinishesShortStreamBeforePrebufferTarget() throws Exception {
        TtsPreviewPlaybackPolicy policy = new TtsPreviewPlaybackPolicy(100L, 200L, 1_000);
        TtsPreviewAudioQueue queue = new TtsPreviewAudioQueue(policy);
        byte[] first = new byte[100];
        byte[] second = new byte[100];

        assertEquals(first.length, queue.offer(first, 0, Duration.ofMillis(50), () -> false));
        assertEquals(50L, queue.bufferedMillis());
        queue.finish();
        assertArrayEquals(first, queue.poll().audio());
        assertEquals(TtsPreviewAudioQueue.PollResult.FINISHED, queue.poll().result());
        assertTrue(queue.canStart());
        assertEquals(0, queue.offer(second, 0, Duration.ofMillis(1), () -> false));
    }

    @Test
    void blocksAtMaxDurationAndCancellationReleasesProducer() throws Exception {
        TtsPreviewAudioQueue queue = new TtsPreviewAudioQueue(new TtsPreviewPlaybackPolicy(100L, 100L, 1_000));
        byte[] sentence = new byte[600];
        int accepted = queue.offer(sentence, 0, Duration.ZERO, () -> false);
        assertEquals(200, accepted);
        CountDownLatch waiting = new CountDownLatch(1);
        AtomicReference<Integer> result = new AtomicReference<>();
        Thread producer = new Thread(() -> {
            result.set(queue.offer(sentence, accepted, Duration.ofSeconds(2), () -> {
                waiting.countDown();
                return false;
            }));
        });
        producer.start();
        assertTrue(waiting.await(1, TimeUnit.SECONDS));
        queue.cancel();
        producer.join(1_000L);
        assertEquals(0, result.get());
        assertEquals(0L, queue.bufferedMillis());
    }
}
