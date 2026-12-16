package com.rheinmetal.tianshu.mc.host;

import com.rheinmetal.tianshu.mc.ui.FileBrowserScreen;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Opens {@link FileBrowserScreen} and turns the player's answer into the picker's result.
 *
 * <p>Everything here is the client: the session idles on no thread of its own, the screen is put up on the next
 * client tick, and the future completes once the screen is gone. The directory the last answer came from is
 * remembered so a second import starts beside the first file instead of back at the game directory.</p>
 */
final class ScreenFileBrowser implements InGameFilePicker.Browser {

    private Path lastDirectory;

    @Override
    public CompletableFuture<Optional<Path>> open(String title, String extension, String filterLabel) {
        CompletableFuture<Optional<Path>> result = new CompletableFuture<>();
        Minecraft minecraft = Minecraft.getInstance();
        AtomicReference<FileBrowserScreen> openedScreen = new AtomicReference<>();
        result.whenComplete((selection, failure) -> {
            if (!result.isCancelled()) {
                openedScreen.set(null);
                return;
            }
            minecraft.execute(() -> {
                try {
                    FileBrowserScreen screen = openedScreen.get();
                    if (screen != null && minecraft.gui.screen() == screen) {
                        screen.onClose();
                    }
                } finally {
                    openedScreen.set(null);
                }
            });
        });
        minecraft.execute(() -> {
            if (result.isDone()) {
                // The picker was closed between the question and this frame, so the session that asked is gone.
                return;
            }
            Screen previous = minecraft.gui.screen();
            FileBrowserScreen screen = new FileBrowserScreen(
                    title,
                    extension,
                    filterLabel,
                    startDirectory(minecraft),
                    chosen -> {
                        Path parent = chosen.getParent();
                        if (parent != null) {
                            lastDirectory = parent;
                        }
                        minecraft.gui.setScreen(previous);
                        result.complete(Optional.of(chosen));
                    },
                    () -> {
                        minecraft.gui.setScreen(previous);
                        result.complete(Optional.empty());
                    });
            openedScreen.set(screen);
            minecraft.gui.setScreen(screen);
        });
        return result;
    }

    private Path startDirectory(Minecraft minecraft) {
        if (lastDirectory == null) {
            lastDirectory = minecraft.gameDirectory.toPath().toAbsolutePath().normalize();
        }
        return lastDirectory;
    }
}
