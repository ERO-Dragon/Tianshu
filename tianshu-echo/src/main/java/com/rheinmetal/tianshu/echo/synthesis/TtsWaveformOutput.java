package com.rheinmetal.tianshu.echo.synthesis;

import com.rheinmetal.tianshu.echo.runtime.TtsRequest;
import java.util.function.BooleanSupplier;

/** One utterance of decoded local speech, including its speed adjustment and delivered-audio metrics. */
public final class TtsWaveformOutput {
    private final TtsAudioSink sink;
    private final int sampleRate;
    private final int textLength;
    private final TtsSynthesisMode mode;
    private final BooleanSupplier cancelled;
    private final SpeechTempo tempo;
    private final long started = System.nanoTime();
    private long deliveredSamples;
    private long firstAudioMillis;

    public TtsWaveformOutput(TtsAudioSink sink, int sampleRate, TtsRequest request,
                             TtsSynthesisMode mode, BooleanSupplier cancelled) {
        this.sink = sink;
        this.sampleRate = sampleRate;
        this.textLength = request.text().length();
        this.mode = mode;
        this.cancelled = () -> cancelled.getAsBoolean() || sink.isCancellationRequested();
        float speed = request.voiceProfile().speed();
        tempo = speed == 1f ? null : new SpeechTempo(sampleRate, speed);
    }

    public void write(float[] mono) {
        if (mono == null || mono.length == 0 || cancelled.getAsBoolean()) return;
        if (tempo == null) {
            deliver(mono);
        } else {
            tempo.write(mono, this::deliver, cancelled);
        }
    }

    public void finish() {
        if (tempo != null) tempo.finish(this::deliver, cancelled);
        if (!cancelled.getAsBoolean()) {
            if (deliveredSamples == 0) {
                throw new IllegalStateException("TTS produced no audio");
            }
            sink.reportSynthesisMetrics(new TtsSynthesisMetrics(mode, textLength,
                    deliveredSamples * 1000 / sampleRate, elapsedMillis(), firstAudioMillis));
        }
    }

    private void deliver(float[] samples) {
        if (cancelled.getAsBoolean()) return;
        byte[] pcm = TtsPcm16AudioConverter.fromMonoFloat(samples);
        if (deliveredSamples == 0) firstAudioMillis = elapsedMillis();
        deliveredSamples += samples.length;
        sink.accept(pcm);
    }

    private long elapsedMillis() {
        return (System.nanoTime() - started) / 1_000_000;
    }
}
