package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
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
    private final Map<Graph, OrtSession> sessions = new HashMap<>();
    private final Object lock = new Object();
    private volatile boolean closed;

    private Zonos3ModelRuntime(Zonos3ModelFiles files, OrtEnvironment environment) {
        this.files = files;
        this.environment = environment;
    }

    public static Zonos3ModelRuntime open(Zonos3ModelFiles files, int intraOpThreads) throws OrtException {
        Zonos3ModelRuntime runtime = new Zonos3ModelRuntime(files, OrtEnvironment.getEnvironment());
        try {
            runtime.sessions.put(Graph.LM, runtime.create(files.lm(), intraOpThreads));
            runtime.sessions.put(Graph.CODEC, runtime.create(files.codec(), intraOpThreads));
            runtime.sessions.put(Graph.SPEAKER, runtime.create(files.speaker(), intraOpThreads));
        } catch (OrtException failure) {
            runtime.close();
            throw failure;
        }
        return runtime;
    }

    public OrtSession session(Graph graph) {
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

    private OrtSession create(Path path, int intraOpThreads) throws OrtException {
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            options.setIntraOpNumThreads(Math.max(1, intraOpThreads));
            options.setInterOpNumThreads(1);
            // The vocoder's pool would otherwise keep spinning against the language model's between frames.
            options.addConfigEntry("session.force_spinning_stop", "1");
            return environment.createSession(path.toString(), options);
        }
    }

    @Override
    public void close() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            for (OrtSession session : sessions.values()) {
                try {
                    session.close();
                } catch (OrtException ignored) {
                    // Closing is best effort: a session that fails to close is already being torn down with the model.
                }
            }
            sessions.clear();
        }
    }
}
