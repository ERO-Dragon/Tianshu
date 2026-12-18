package com.rheinmetal.tianshu.echo.synthesis.zonos3;

/**
 * Thrown when the caller cancelled a synthesis that was already generating frames.
 *
 * <p>Distinct from a failure: nothing went wrong, the caller stopped asking for the rest, and the frames produced so
 * far are discarded rather than played as a truncated utterance.</p>
 */
public class Zonos3GenerationCancelledException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final int generatedFrames;

    public Zonos3GenerationCancelledException(int generatedFrames) {
        super("ZONOS3 generation was cancelled after " + generatedFrames + " frames");
        this.generatedFrames = generatedFrames;
    }

    public int generatedFrames() {
        return generatedFrames;
    }
}
