package com.rheinmetal.tianshu.echo.synthesis;

import org.junit.jupiter.api.Test;

import static com.rheinmetal.tianshu.echo.synthesis.TtsSynthesisMode.FULL;
import static com.rheinmetal.tianshu.echo.synthesis.TtsSynthesisMode.STREAMING;
import static org.junit.jupiter.api.Assertions.assertEquals;

class Zonos3TtsBackendTest {
    @Test
    void livePlaybackRespectsBothRequestedModeAndInstalledDecoder() {
        Sink live = new Sink(TtsAudioDelivery.PLAYBACK, STREAMING);
        assertEquals(STREAMING, Zonos3TtsBackend.synthesisMode(live, true));
        assertEquals(FULL, Zonos3TtsBackend.synthesisMode(live, false));
        assertEquals(FULL, Zonos3TtsBackend.synthesisMode(new Sink(TtsAudioDelivery.PLAYBACK, FULL), true));
    }

    @Test
    void bufferedAndCompleteDeliveriesUseOneDecodeEvenWhenTheSchedulerPrefersStreaming() {
        assertEquals(FULL, Zonos3TtsBackend.synthesisMode(new Sink(TtsAudioDelivery.PREPARED_PLAYBACK, STREAMING), true));
        assertEquals(FULL, Zonos3TtsBackend.synthesisMode(new Sink(TtsAudioDelivery.COMPLETE_RESULT, STREAMING), true));
    }

    private record Sink(TtsAudioDelivery delivery, TtsSynthesisMode preferredSynthesisMode) implements TtsAudioSink {
        @Override
        public void accept(byte[] audio) {
            throw new AssertionError("Choosing a mode must not emit audio");
        }
    }
}
