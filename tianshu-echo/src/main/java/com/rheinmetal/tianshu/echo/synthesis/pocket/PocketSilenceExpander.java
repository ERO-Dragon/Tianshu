package com.rheinmetal.tianshu.echo.synthesis.pocket;

/** Soft downward expansion near Mimi's own measured noise floor. One instance per utterance. */
final class PocketSilenceExpander {
    private final double quietPower;
    private final double transitionPower;
    private final int window;
    private double previousGain;

    PocketSilenceExpander(double silencePower, int sampleRate) {
        // Up to 6 dB above the measured floor is codec noise territory. Reach unity by +12 dB.
        quietPower = 4 * silencePower;
        transitionPower = 12 * silencePower;
        window = Math.max(1, sampleRate / 200); // 5 ms divides each 80 ms Mimi frame.
        previousGain = 1;
    }

    void process(float[] pcm) {
        if (transitionPower <= 0) return;
        for (int start = 0; start < pcm.length; start += window) {
            int end = Math.min(start + window, pcm.length);
            int count = end - start;
            double energy = 0;
            for (int i = start; i < end; i++) energy += pcm[i] * (double) pcm[i];
            double gain = Math.max(0, Math.min(1, (energy / count - quietPower) / transitionPower));
            if (gain != 1 || previousGain != 1) {
                double step = (gain - previousGain) / count;
                for (int i = start; i < end; i++) pcm[i] *= previousGain + step * (i - start + 1);
            }
            previousGain = gain;
        }
    }
}
