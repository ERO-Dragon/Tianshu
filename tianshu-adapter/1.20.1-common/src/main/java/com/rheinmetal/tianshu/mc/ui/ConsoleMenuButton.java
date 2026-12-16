package com.rheinmetal.tianshu.mc.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.OptionsScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.function.Consumer;

/** Places the console in spare menu space without changing vanilla's layout. */
public final class ConsoleMenuButton extends Button {
    private static final int SIZE = Button.DEFAULT_HEIGHT;
    private static final int GAP = 4;
    private static final int ICON_SIZE = 16;
    private static final Component TITLE = Component.translatable("tianshu.gui.settings.console");
    private static final Component RETURN_TO_GAME = Component.translatable("menu.returnToGame");
    private static final Component SOUNDS = Component.translatable("options.sounds");
    // 1.20.1 has no sprite atlas backed icon button (SpriteIconButton arrived in 1.20.3), so the icon is an ordinary
    // texture blitted into the middle of a normal button: a full texture path is what this line's blit resolves.
    private static final ResourceLocation ICON =
            new ResourceLocation("tianshu", "textures/gui/sprites/console.png");
    private final Button anchor;

    // Package-private like the anchor it follows: the placement rules are what the tests exercise.
    ConsoleMenuButton(Button anchor, Runnable open) {
        super(0, 0, SIZE, SIZE, TITLE, button -> open.run(), DEFAULT_NARRATION);
        this.anchor = anchor;
        setTooltip(Tooltip.create(TITLE));
    }

    @Override
    public void renderString(GuiGraphics graphics, Font font, int color) {
        graphics.blit(ICON,
                getX() + (getWidth() - ICON_SIZE) / 2,
                getY() + (getHeight() - ICON_SIZE) / 2,
                0.0F, 0.0F, ICON_SIZE, ICON_SIZE, ICON_SIZE, ICON_SIZE);
    }

    public static void install(Screen screen, Consumer<Button> addWidget, Runnable open) {
        Component target;
        if (screen instanceof PauseScreen) {
            target = RETURN_TO_GAME;
        } else if (screen instanceof OptionsScreen) {
            target = SOUNDS;
        } else {
            return;
        }

        if (screen.children().stream().anyMatch(ConsoleMenuButton.class::isInstance)) return;
        for (var child : screen.children()) {
            if (child instanceof Button button && button.visible && target.equals(button.getMessage())) {
                ConsoleMenuButton entry = new ConsoleMenuButton(button, open);
                entry.place(screen.width, screen.height, screen.children());
                addWidget.accept(entry);
                return;
            }
        }
    }

    // Vanilla can reposition widgets without rebuilding them, and other mods may add buttons after initialization.
    public static void refresh(Screen screen) {
        if (!(screen instanceof PauseScreen || screen instanceof OptionsScreen)) return;
        for (var child : screen.children()) {
            if (child instanceof ConsoleMenuButton entry) {
                entry.place(screen.width, screen.height, screen.children());
                return;
            }
        }
    }

    void place(int width, int height, Iterable<? extends GuiEventListener> widgets) {
        int x = anchor.getX() + anchor.getWidth() + GAP;
        int y = anchor.getY() + (anchor.getHeight() - SIZE) / 2;
        if (!fits(x, y, width, height, widgets)) {
            x = width - SIZE - GAP;
            y = GAP;
            if (!fits(x, y, width, height, widgets)) {
                visible = false;
                active = false;
                return;
            }
        }
        // This line positions widgets through the coordinate setters; `setPosition` is the 1.20.2+ shorthand.
        setX(x);
        setY(y);
        active = visible = anchor.visible;
    }

    private boolean fits(int x, int y, int width, int height, Iterable<? extends GuiEventListener> widgets) {
        if (x < 0 || y < 0 || x + SIZE > width || y + SIZE > height) return false;
        for (var child : widgets) {
            if (child instanceof AbstractWidget widget && widget != this && widget.visible
                    && x < widget.getX() + widget.getWidth() + GAP && x + SIZE + GAP > widget.getX()
                    && y < widget.getY() + widget.getHeight() + GAP && y + SIZE + GAP > widget.getY()) {
                return false;
            }
        }
        return true;
    }
}
