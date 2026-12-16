package com.rheinmetal.tianshu.mc.host;

import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.host.ClientFilePicker;
import com.rheinmetal.tianshu.client.host.ClientTextProvider;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * The host's file picker, answered by an in-game browser instead of a native dialog.
 *
 * <p>26.3 replaces GLFW with SDL3 and ships no native file dialog at all — tinyfiledialogs is not on the class path
 * any more — so the question {@link ClientFilePicker} states is answered by a screen the client already draws: a
 * directory list filtered to one extension, with the chosen absolute path coming back as the result.</p>
 *
 * <p>The interface is unchanged, which is the point: a module that asks for a {@code .wav} cannot tell whether the
 * host answered with a native dialog or with this screen. What does change is what the player sees, so the
 * differences are stated where they are real: the browser starts inside a directory instead of wherever the
 * operating system last pointed, and a path outside it is reached by typing it into the screen's path field.</p>
 */
public final class InGameFilePicker implements ClientFilePicker, AutoCloseable {

    /**
     * The screen that answers the question.
     *
     * <p>Kept behind an interface so the lifecycle below — one open question at a time, cancellation on close —
     * is settled without a client to run it in.</p>
     */
    @FunctionalInterface
    interface Browser {
        /** Shows the browser; completes with the chosen file, or with empty when the player cancels. */
        CompletableFuture<Optional<Path>> open(String title, String extension, String filterLabel);
    }

    private final ClientTextProvider texts;
    private final Browser browser;
    private CompletableFuture<Optional<Path>> pending;
    private boolean closed;

    public InGameFilePicker(ClientTextProvider texts) {
        this(texts, new ScreenFileBrowser());
    }

    InGameFilePicker(ClientTextProvider texts, Browser browser) {
        this.texts = texts;
        this.browser = browser;
    }

    @Override
    public synchronized CompletableFuture<Optional<Path>> chooseFile(UiText title, String extension, UiText filterLabel) {
        if (closed) {
            return CompletableFuture.failedFuture(new IllegalStateException("FILE_PICKER_CLOSED"));
        }
        if (pending != null && !pending.isDone()) {
            return pending;
        }
        if (extension == null || extension.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("FILE_PICKER_EXTENSION_BLANK"));
        }
        String normalized = extension.trim().toLowerCase(Locale.ROOT);
        try {
            pending = browser.open(texts.text(title), normalized, texts.text(filterLabel));
        } catch (RuntimeException cannotOpen) {
            // A screen that cannot be built is still an answer to the caller: the future fails where the caller
            // already handles failure, instead of the exception escaping into the settings code that asked.
            return CompletableFuture.failedFuture(cannotOpen);
        }
        return pending;
    }

    @Override
    public synchronized void close() {
        closed = true;
        if (pending != null) {
            // The browser shows itself on the client thread; a cancelled future is what tells that frame — which
            // may not have run yet — that the session is gone and the screen must not open.
            pending.cancel(false);
        }
        pending = null;
    }
}
