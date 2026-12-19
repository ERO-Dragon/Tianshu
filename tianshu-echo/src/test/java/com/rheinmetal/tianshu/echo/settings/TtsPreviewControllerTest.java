package com.rheinmetal.tianshu.echo.settings;

import com.rheinmetal.tianshu.client.host.ClientScheduler;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class TtsPreviewControllerTest {
    @Test
    void looksUpTheCurrentServiceOnEveryUseAndToleratesItsAbsenceDuringRefresh() {
        AtomicInteger lookups = new AtomicInteger();
        TtsPreviewController controller = new TtsPreviewController(() -> {
            lookups.incrementAndGet();
            return null;
        }, new ClientScheduler() {
            @Override
            public void execute(Runnable task) {
            }

            @Override
            public boolean isOnMainThread() {
                return true;
            }
        }, () -> {}, message -> {});

        assertFalse(controller.canStart());
        assertFalse(controller.running());
        controller.stop();

        assertEquals(3, lookups.get(), "the service must not be cached across a module refresh");
    }
}
