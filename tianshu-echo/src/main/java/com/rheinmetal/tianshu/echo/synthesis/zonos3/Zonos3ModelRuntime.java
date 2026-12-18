package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.io.IOException;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;

/**
 * Owns the three ONNX sessions of a ZONOS3 model and nothing else.
 *
 * <p>The sessions are created once and reused: the graphs are 1.4 GB together and building them costs seconds, so a
 * backend must never create one per request. Closing this runtime is the only thing that releases them.</p>
 */
public final class Zonos3ModelRuntime implements AutoCloseable {
    public enum Graph {
        LM,
        CODEC,
        SPEAKER
    }

    private final Zonos3ModelFiles files;
    private final OrtEnvironment environment;
    private final Map<Graph, OrtSession> sessions = new EnumMap<>(Graph.class);
    private volatile boolean closed;

    private Zonos3ModelRuntime(Zonos3ModelFiles files, OrtEnvironment environment) {
        this.files = files;
        this.environment = environment;
    }

    public static Zonos3ModelRuntime open(Zonos3ModelFiles files, int intraOpThreads) throws IOException {
        Path decoder = files.decoderForInference();
        Zonos3ModelRuntime runtime = new Zonos3ModelRuntime(files, OrtEnvironment.getEnvironment());
        try {
            runtime.openSession(Graph.LM, files.lm(), intraOpThreads);
            runtime.openSession(Graph.CODEC, decoder, intraOpThreads);
            runtime.openSession(Graph.SPEAKER, files.speaker(), intraOpThreads);
            return runtime;
        } catch (RuntimeException | Error failure) {
            try {
                runtime.close();
            } catch (RuntimeException | Error cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /**
     * Names the one mismatch that reads as a generic load failure.
     *
     * <p>The graphs are exported against a newer ONNX Runtime than 1.24, and a Foundry that carries the older native
     * library fails with "API version [23] not available" — true, but it says nothing about what to install. The
     * dependency range already asks for 1.1.2; when a shadowed or downgraded native library defeats that, this is the
     * message that identifies it.</p>
     */
    private static IllegalStateException explain(OrtException failure) {
        String message = String.valueOf(failure.getMessage());
        String hint = message.contains("API version")
                ? "ZONOS3 needs ONNX Runtime 1.32 (Foundry 1.1.2 or newer); the native library on the classpath is "
                + "older: "
                : "ZONOS3 could not open one of its graphs: ";
        return new IllegalStateException(hint + message, failure);
    }

    public synchronized OrtSession session(Graph graph) {
        OrtSession session = sessions.get(graph);
        if (session == null || closed) {
            throw new IllegalStateException("ZONOS3 runtime is closed or graph " + graph + " was never opened");
        }
        return session;
    }

    public OrtEnvironment environment() {
        return environment;
    }

    public Zonos3ModelFiles files() {
        return files;
    }

    public boolean isOpen() {
        return !closed;
    }

    private void openSession(Graph graph, Path path, int intraOpThreads) {
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            options.setIntraOpNumThreads(Math.max(1, intraOpThreads));
            options.setInterOpNumThreads(1);
            // The vocoder's pool would otherwise keep spinning against the language model's between frames.
            options.addConfigEntry("session.force_spinning_stop", "1");
            // Register ownership before closing the options, which may itself fail.
            sessions.put(graph, environment.createSession(path.toString(), options));
        } catch (OrtException failure) {
            throw explain(failure);
        }
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        // try-with-resources unwinds even a partially opened runtime and preserves all close failures.
        try (OrtSession lm = sessions.remove(Graph.LM);
             OrtSession codec = sessions.remove(Graph.CODEC);
             OrtSession speaker = sessions.remove(Graph.SPEAKER)) {
            // Closing the sessions in reverse construction order is the entire operation.
        } catch (OrtException failure) {
            throw new IllegalStateException("could not release ZONOS3 sessions", failure);
        }
    }
}
