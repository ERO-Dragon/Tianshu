package com.rheinmetal.tianshu.mc.ui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * The in-game answer to "pick a file", for the versions that ship no native dialog.
 *
 * <p>It shows one directory at a time: the parent as {@code ..}, then the folders, then the files whose name ends
 * in the extension the caller asked for. A folder row navigates, a file row selects, and the chosen absolute path
 * is the screen's whole result. Escape and Cancel both answer "nothing chosen", which is what the caller already
 * treats as "the player changed their mind".</p>
 *
 * <p>The path field is not decoration: a native dialog can be pointed anywhere, so the screen keeps that reach by
 * letting a path be typed and pressing Enter. Without it the browser could only ever see the subtree it started
 * in, and that would be a capability lost rather than a dialog replaced.</p>
 */
public final class FileBrowserScreen extends Screen {

    private static final int MARGIN = 12;
    private static final int ROW_HEIGHT = 12;
    private static final int PATH_FIELD_HEIGHT = 16;
    private static final int BUTTON_HEIGHT = 20;
    private static final int BUTTON_WIDTH = 100;
    private static final int TITLE_Y = 10;

    private final String extension;
    private final Component filterHint;
    private final Component emptyLabel;
    private final Component unreadableLabel;
    private final Consumer<Path> onChoose;
    private final Runnable onCancel;

    private Path directory;
    private List<Row> rows = List.of();
    private Component notice;
    private Path selection;
    private int scroll;
    private EditBox pathField;
    private Button chooseButton;
    private boolean filterHintVisible;

    /**
     * @param title       the caller's title, already translated
     * @param extension   the extension to show, without the dot and already lower-cased
     * @param filterLabel the caller's name for that kind of file, already translated
     * @param directory   where the list opens
     * @param onChoose    receives the absolute path of the chosen file, exactly once
     * @param onCancel    runs when the player leaves without choosing, exactly once
     */
    public FileBrowserScreen(String title, String extension, String filterLabel, Path directory,
                             Consumer<Path> onChoose, Runnable onCancel) {
        super(Component.literal(title));
        this.extension = extension;
        this.filterHint = Component.literal(filterLabel + " (*." + extension + ")");
        this.emptyLabel = Component.translatable("tianshu.gui.file_picker.empty");
        this.unreadableLabel = Component.translatable("tianshu.gui.file_picker.unreadable");
        this.directory = directory;
        this.onChoose = onChoose;
        this.onCancel = onCancel;
    }

    @Override
    protected void init() {
        int titleWidth = font.width(title);
        int hintWidth = font.width(filterHint);
        // A narrow window drops the hint rather than letting the two labels overlap.
        filterHintVisible = MARGIN + titleWidth + MARGIN + hintWidth <= width - MARGIN;

        pathField = new EditBox(font, MARGIN, TITLE_Y + 14, Math.max(40, width - MARGIN * 2), PATH_FIELD_HEIGHT,
                Component.translatable("tianshu.gui.file_picker.path"));
        pathField.setMaxLength(512);
        pathField.setValue(directory.toString());
        addRenderableWidget(pathField);

        chooseButton = Button.builder(Component.translatable("tianshu.gui.file_picker.choose"), button -> choose())
                .pos(width - MARGIN - BUTTON_WIDTH, height - BUTTON_HEIGHT - 8)
                .size(BUTTON_WIDTH, BUTTON_HEIGHT)
                .build();
        addRenderableWidget(chooseButton);

        addRenderableWidget(Button.builder(Component.translatable("tianshu.gui.file_picker.cancel"), button -> onCancel.run())
                .pos(MARGIN, height - BUTTON_HEIGHT - 8)
                .size(BUTTON_WIDTH, BUTTON_HEIGHT)
                .build());

        refresh();
    }

    private int listTop() {
        return pathField == null ? TITLE_Y + 30 : pathField.getY() + PATH_FIELD_HEIGHT + 6;
    }

    private int listBottom() {
        return Math.max(listTop() + ROW_HEIGHT, height - BUTTON_HEIGHT - 16);
    }

    private int visibleRows() {
        return Math.max(1, (listBottom() - listTop()) / ROW_HEIGHT);
    }

    /** Re-reads the current directory. Called on open and on every navigation. */
    private void refresh() {
        rows = read(directory);
        scroll = 0;
        selection = null;
        if (chooseButton != null) {
            chooseButton.active = false;
        }
        if (pathField != null) {
            pathField.setValue(directory.toString());
        }
    }

    private List<Row> read(Path target) {
        notice = null;
        if (target == null || !Files.isDirectory(target)) {
            notice = unreadableLabel;
            return List.of();
        }
        List<Row> found = new ArrayList<>();
        Path parent = target.getParent();
        if (parent != null) {
            found.add(new Row("..", parent, true));
        }
        List<Row> entries = new ArrayList<>();
        try (Stream<Path> children = Files.list(target)) {
            children.forEach(child -> {
                Path name = child.getFileName();
                if (name == null) {
                    return;
                }
                String label = name.toString();
                if (Files.isDirectory(child)) {
                    entries.add(new Row(label, child, true));
                } else if (label.toLowerCase(Locale.ROOT).endsWith("." + extension)) {
                    // The caller asked for one extension; a file that cannot be imported is not offered, the way a
                    // native dialog's pattern hides it too.
                    entries.add(new Row(label, child, false));
                }
            });
        } catch (IOException | SecurityException unreadable) {
            notice = unreadableLabel;
            return List.of();
        }
        entries.sort((left, right) -> {
            if (left.directory() != right.directory()) {
                return left.directory() ? -1 : 1;
            }
            return left.label().compareToIgnoreCase(right.label());
        });
        found.addAll(entries);
        if (entries.isEmpty()) {
            notice = emptyLabel;
        }
        return List.copyOf(found);
    }

    private void navigate(Path target) {
        if (target == null || !Files.isDirectory(target)) {
            return;
        }
        directory = target;
        refresh();
    }

    private void choose() {
        Path chosen = selection;
        if (chosen == null) {
            return;
        }
        onChoose.accept(chosen);
    }

    private void select(Row row) {
        selection = row.path();
        if (chooseButton != null) {
            chooseButton.active = true;
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor guiGraphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(guiGraphics, mouseX, mouseY, partialTick);
        guiGraphics.centeredText(font, title, width / 2, TITLE_Y, 0xFFFFFFFF);
        if (filterHintVisible) {
            guiGraphics.text(font, filterHint, width - MARGIN - font.width(filterHint), TITLE_Y, 0xFFA0A0A0, false);
        }

        int top = listTop();
        int bottom = listBottom();
        guiGraphics.fill(MARGIN - 2, top - 2, width - MARGIN + 2, bottom + 2, 0x66000000);
        if (notice != null) {
            guiGraphics.centeredText(font, notice, width / 2, top + 4, 0xFFC0C0C0);
            return;
        }
        int visible = visibleRows();
        for (int row = 0; row < visible && scroll + row < rows.size(); row++) {
            Row entry = rows.get(scroll + row);
            int rowY = top + row * ROW_HEIGHT;
            boolean hovered = mouseX >= MARGIN && mouseX < width - MARGIN && mouseY >= rowY && mouseY < rowY + ROW_HEIGHT;
            boolean selected = entry.path().equals(selection);
            int background = selected ? 0x80336699 : hovered ? 0x33FFFFFF : 0;
            if (background != 0) {
                guiGraphics.fill(MARGIN, rowY, width - MARGIN, rowY + ROW_HEIGHT, background);
            }
            int color = entry.directory() ? 0xFFFFE08A : 0xFFE8E8E8;
            Component label = Component.literal(entry.directory() && !"..".equals(entry.label())
                    ? entry.label() + "/"
                    : entry.label());
            int room = Math.max(0, width - MARGIN * 2 - 4);
            guiGraphics.text(font, Language.getInstance().getVisualOrder(font.substrByWidth(label, room)),
                    MARGIN + 2, rowY + 2, color, false);
        }
        drawScrollbar(guiGraphics, top, bottom, visible);
    }

    private void drawScrollbar(GuiGraphicsExtractor guiGraphics, int top, int bottom, int visible) {
        if (rows.size() <= visible) {
            return;
        }
        int track = bottom - top;
        int thumb = Math.max(8, track * visible / rows.size());
        int travel = Math.max(0, track - thumb);
        int offset = Math.max(0, rows.size() - visible);
        int thumbY = top + (offset == 0 ? 0 : travel * scroll / offset);
        guiGraphics.fill(width - MARGIN, top, width - MARGIN + 2, bottom, 0x40FFFFFF);
        guiGraphics.fill(width - MARGIN, thumbY, width - MARGIN + 2, thumbY + thumb, 0xFFBBBBBB);
    }

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        double mouseX = event.x();
        double mouseY = event.y();
        if (UiMouse.isLeft(event.button()) && notice == null
                && mouseX >= MARGIN && mouseX < width - MARGIN
                && mouseY >= listTop() && mouseY < listBottom()) {
            int index = scroll + (int) ((mouseY - listTop()) / ROW_HEIGHT);
            if (index >= 0 && index < rows.size()) {
                Row row = rows.get(index);
                if (row.directory()) {
                    navigate(row.path());
                } else if (row.path().equals(selection)) {
                    // Clicking the selected file again is the second half of a double click: take it and go.
                    select(row);
                    choose();
                } else {
                    select(row);
                }
                return true;
            }
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int maximum = Math.max(0, rows.size() - visibleRows());
        if (maximum == 0) {
            return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }
        int next = scroll - (int) Math.signum(scrollY);
        scroll = Math.max(0, Math.min(maximum, next));
        return true;
    }

    @Override
    public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
        if (event.key() == com.mojang.blaze3d.platform.InputConstants.KEY_RETURN && pathField != null && pathField.isFocused()) {
            try {
                navigate(Path.of(pathField.getValue().trim()));
            } catch (java.nio.file.InvalidPathException malformed) {
                // A path the platform cannot even represent: leave the list where it is and let the player retype.
                pathField.setValue(directory.toString());
            }
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        onCancel.run();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private record Row(String label, Path path, boolean directory) {
    }
}
