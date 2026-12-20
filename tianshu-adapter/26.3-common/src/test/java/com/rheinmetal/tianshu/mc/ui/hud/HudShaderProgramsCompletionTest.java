package com.rheinmetal.tianshu.mc.ui.hud;

import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HudShaderProgramsCompletionTest {

    @Test
    void settlesExceptionalCompilationOnTheClientExecutor() throws InterruptedException {
        ArrayDeque<Runnable> clientTasks = new ArrayDeque<>();
        Executor clientExecutor = clientTasks::add;
        CompletableFuture<Integer> compilation = new CompletableFuture<>();
        CompletableFuture<Integer> finished = compilation.thenApplyAsync(value -> value, Runnable::run);
        AtomicReference<Thread> settlementThread = new AtomicReference<>();
        AtomicReference<Throwable> settlementError = new AtomicReference<>();
        IllegalStateException compileFailure = new IllegalStateException("shader compile failed");

        HudShaderPrograms.settleOnClientThread(finished, clientExecutor, (value, error) -> {
            settlementThread.set(Thread.currentThread());
            settlementError.set(error);
        });

        Thread shaderWorker = new Thread(() -> compilation.completeExceptionally(compileFailure), "shader-worker");
        shaderWorker.start();
        shaderWorker.join();

        assertNull(settlementThread.get());
        assertEquals(1, clientTasks.size());
        clientTasks.remove().run();

        assertSame(Thread.currentThread(), settlementThread.get());
        assertTrue(settlementError.get() instanceof java.util.concurrent.CompletionException);
        assertSame(compileFailure, settlementError.get().getCause());
    }

    @Test
    void reloadUsesFreshShaderSourceUntilThePreviousCompileSettles() {
        HudShaderPrograms.ShaderSources sources = new HudShaderPrograms.ShaderSources();
        TrackingShaderSource beforeReload = new TrackingShaderSource();
        TrackingShaderSource afterReload = new TrackingShaderSource();
        AtomicInteger sourceLoads = new AtomicInteger();

        HudShaderPrograms.ShaderSources.Generation firstCompile = sources.acquire(() -> {
            sourceLoads.incrementAndGet();
            return beforeReload;
        });
        HudShaderPrograms.ShaderSources.Generation overlappingCompile = sources.acquire(() -> {
            sourceLoads.incrementAndGet();
            return afterReload;
        });

        assertSame(firstCompile, overlappingCompile);
        assertEquals(1, sourceLoads.get());

        sources.retire();
        HudShaderPrograms.ShaderSources.Generation reloadedCompile = sources.acquire(() -> {
            sourceLoads.incrementAndGet();
            return afterReload;
        });

        assertNotSame(firstCompile, reloadedCompile);
        assertEquals(2, sourceLoads.get());
        assertEquals(0, beforeReload.closeCount());

        sources.release(overlappingCompile);
        assertEquals(0, beforeReload.closeCount());
        assertEquals(0, afterReload.closeCount());

        sources.release(firstCompile);
        assertEquals(1, beforeReload.closeCount());
        assertEquals(0, afterReload.closeCount());

        sources.release(reloadedCompile);
        assertEquals(1, afterReload.closeCount());
    }

    private static final class TrackingShaderSource implements ShaderSource {
        private int closeCount;

        @Override
        public String getShader(Identifier shader, ShaderType type) {
            return null;
        }

        @Override
        public CachedIncludeSource getInclude(Identifier include) {
            return null;
        }

        @Override
        public void close() {
            closeCount++;
        }

        int closeCount() {
            return closeCount;
        }
    }
}
