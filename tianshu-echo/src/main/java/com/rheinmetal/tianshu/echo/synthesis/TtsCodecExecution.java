package com.rheinmetal.tianshu.echo.synthesis;

import java.util.function.BooleanSupplier;

public interface TtsCodecExecution {
    Task submit(Runnable work);

    interface Task {
        boolean accepted();

        void cancel(String reason);

        void await(BooleanSupplier cancellationRequested) throws Exception;

        /** Return only after the worker has released its model, preserving the caller's interruption. */
        default void cancelAndAwait(String reason) {
            cancel(reason);
            boolean interrupted = Thread.interrupted();
            try {
                while (true) {
                    try {
                        await(() -> false);
                        return;
                    } catch (InterruptedException retry) {
                        interrupted = true;
                    } catch (Exception | LinkageError settled) {
                        return;
                    }
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
