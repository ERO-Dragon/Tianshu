package com.rheinmetal.tianshu.mc.host;

import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.host.ClientTextProvider;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class NativeFilePickerTest {
    private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
    private final UiText title = UiText.literal("Select");
    private final UiText filter = UiText.literal("Audio");
    private final ClientTextProvider texts = new ClientTextProvider() {
        public String text(UiText text) { return text.value(); }
        public String currentLanguage() { return "en_us"; }
        public boolean hasKey(String key) { return false; }
    };

    @Test
    void opensOnceWithTranslatedLabelsAndReturnsTheSelectedPath() {
        Path sample = Path.of("音色 sample.wav");
        try (var picker = new NativeFilePicker(texts, tasks::add, (caption, pattern, label) -> {
            assertEquals(title.value(), caption);
            assertEquals(filter.value(), label);
            assertEquals("*.wav", pattern);
            return sample.toString();
        })) {
            var selected = picker.chooseFile(title, " WAV ", filter);
            assertFalse(selected.isDone());
            assertSame(selected, picker.chooseFile(title, "wav", filter));
            tasks.remove().run();
            assertTrue(tasks.isEmpty());
            assertEquals(sample, selected.join().orElseThrow());
        }
    }

    @Test
    void cancelledAndFailedDialogsCanBeOpenedAgain() {
        var calls = new AtomicInteger();
        try (var picker = new NativeFilePicker(texts, tasks::add, (caption, pattern, label) -> {
            if (calls.getAndIncrement() == 0) throw new IllegalStateException("dialog failed");
            return null;
        })) {
            var failed = picker.chooseFile(title, "wav", filter);
            tasks.remove().run();
            assertThrows(CompletionException.class, failed::join);
            var cancelled = picker.chooseFile(title, "wav", filter);
            tasks.remove().run();
            assertTrue(cancelled.join().isEmpty());
            var retry = picker.chooseFile(title, "wav", filter);
            assertFalse(retry.isDone());
        }
    }

    @Test
    void closingBeforeDispatchCancelsWithoutOpeningTheDialog() {
        var picker = new NativeFilePicker(texts, tasks::add, (caption, pattern, label) -> fail("closed dialog opened"));
        var selected = picker.chooseFile(title, "wav", filter);
        picker.close();
        tasks.remove().run();
        assertTrue(selected.isCancelled());
        assertTrue(picker.chooseFile(title, "wav", filter).isCompletedExceptionally());
    }
}
