package com.rheinmetal.tianshu.mc.host;

import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.host.ClientFilePicker;
import com.rheinmetal.tianshu.client.host.ClientTextProvider;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public final class NativeFilePicker implements ClientFilePicker, AutoCloseable {
    // tinyfiledialogs owns process-wide native buffers. Serialize calls across client sessions.
    private static final Executor DIALOG_THREAD = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "Tianshu file picker");
        thread.setDaemon(true);
        return thread;
    });

    @FunctionalInterface
    interface Dialog {
        String open(String title, String pattern, String label);
    }

    private final ClientTextProvider texts;
    private final Executor executor;
    private final Dialog dialog;
    private CompletableFuture<Optional<Path>> pending;
    private boolean closed;

    public NativeFilePicker(ClientTextProvider texts) {
        this(texts, DIALOG_THREAD, NativeFilePicker::openDialog);
    }

    NativeFilePicker(ClientTextProvider texts, Executor executor, Dialog dialog) {
        this.texts = texts;
        this.executor = executor;
        this.dialog = dialog;
    }

    @Override
    public synchronized CompletableFuture<Optional<Path>> chooseFile(UiText title, String extension, UiText filterLabel) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("FILE_PICKER_CLOSED"));
        if (pending != null && !pending.isDone()) return pending;
        if (extension == null || extension.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("FILE_PICKER_EXTENSION_BLANK"));
        }
        String dialogTitle = texts.text(title);
        String label = texts.text(filterLabel);
        String pattern = "*." + extension.trim().toLowerCase(Locale.ROOT);
        pending = CompletableFuture.supplyAsync(() -> {
            String selected = dialog.open(dialogTitle, pattern, label);
            return Optional.ofNullable(selected).map(Path::of);
        }, executor);
        return pending;
    }

    private static String openDialog(String title, String pattern, String label) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            return TinyFileDialogs.tinyfd_openFileDialog(title, "", stack.pointers(stack.UTF8(pattern)), label, false);
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        if (pending != null) pending.cancel(false);
        pending = null;
    }
}
