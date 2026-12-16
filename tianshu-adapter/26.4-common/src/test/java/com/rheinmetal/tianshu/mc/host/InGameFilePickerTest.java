package com.rheinmetal.tianshu.mc.host;

import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.host.ClientTextProvider;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The picker's own contract: one question at a time, the caller's words resolved once, and an answer — chosen,
 * cancelled or failed — in every case. What the browser draws is not this test's business.
 */
class InGameFilePickerTest {
    private final UiText title = UiText.literal("Select");
    private final UiText filter = UiText.literal("Audio");
    private final ClientTextProvider texts = new ClientTextProvider() {
        public String text(UiText text) { return text.value(); }
        public String currentLanguage() { return "en_us"; }
        public boolean hasKey(String key) { return false; }
    };

    @Test
    void asksWithTheCallersWordsAndReturnsTheChosenPath() {
        Path sample = Path.of("损坏 sample.wav");
        CompletableFuture<Optional<Path>> asked = new CompletableFuture<>();
        try (var picker = new InGameFilePicker(texts, (caption, extension, label) -> {
            assertEquals(title.value(), caption);
            assertEquals(filter.value(), label);
            assertEquals("wav", extension);
            return asked;
        })) {
            var selected = picker.chooseFile(title, " WAV ", filter);
            assertFalse(selected.isDone());
            assertSame(selected, picker.chooseFile(title, "wav", filter));
            asked.complete(Optional.of(sample));
            assertEquals(sample, selected.join().orElseThrow());
        }
    }

    @Test
    void oneQuestionAtATimeAndTheNextOneIsAskedAgain() {
        var calls = new AtomicInteger();
        ArrayDeque<CompletableFuture<Optional<Path>>> answers = new ArrayDeque<>();
        try (var picker = new InGameFilePicker(texts, (caption, extension, label) -> {
            calls.incrementAndGet();
            CompletableFuture<Optional<Path>> next = new CompletableFuture<>();
            answers.add(next);
            return next;
        })) {
            var first = picker.chooseFile(title, "wav", filter);
            assertSame(first, picker.chooseFile(title, "wav", filter));
            assertEquals(1, calls.get());
            answers.remove().complete(Optional.empty());
            var second = picker.chooseFile(title, "wav", filter);
            assertNotSame(first, second);
            assertEquals(2, calls.get());
        }
    }

    @Test
    void aBlankExtensionFailsWithoutOpeningAnything() {
        try (var picker = new InGameFilePicker(texts, (caption, extension, label) -> fail("asked for a blank filter"))) {
            var failed = picker.chooseFile(title, "  ", filter);
            assertTrue(failed.isCompletedExceptionally());
            assertInstanceOf(IllegalArgumentException.class, assertThrows(CompletionException.class, failed::join).getCause());
        }
    }

    @Test
    void aBrowserThatCannotOpenFailsTheFutureInsteadOfThrowing() {
        try (var picker = new InGameFilePicker(texts, (caption, extension, label) -> {
            throw new IllegalStateException("no screen");
        })) {
            var failed = picker.chooseFile(title, "wav", filter);
            assertTrue(failed.isCompletedExceptionally());
            assertInstanceOf(IllegalStateException.class, assertThrows(CompletionException.class, failed::join).getCause());
        }
    }

    @Test
    void closingCancelsTheOpenQuestionAndRefusesNewOnes() {
        // The browser shows itself on the client thread, so "closed before the screen appeared" is a real state:
        // the screen has to learn that the question went away instead of putting itself up for nobody.
        CompletableFuture<Optional<Path>> shown = new CompletableFuture<>();
        var picker = new InGameFilePicker(texts, (caption, extension, label) -> shown);
        var selected = picker.chooseFile(title, "wav", filter);
        picker.close();
        assertTrue(selected.isCancelled());
        assertTrue(shown.isCancelled());
        assertTrue(picker.chooseFile(title, "wav", filter).isCompletedExceptionally());
    }
}
