package com.rheinmetal.tianshu.mc.ui;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ScaledWidgetSprites;
import net.minecraft.client.gui.components.SpriteIconButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.function.Consumer;

/** Places the console in spare menu space without changing vanilla's layout. */
public final class ConsoleMenuButton extends SpriteIconButton {
    private static final int SIZE = Button.DEFAULT_HEIGHT;
    private static final int GAP = 4;
    private static final int ICON = 16;
    private static final Component TITLE = Component.translatable("tianshu.gui.settings.console");
    private static final Component RETURN_TO_GAME = Component.translatable("menu.returnToGame");
    private static final Component SOUNDS = Component.translatable("options.sounds");
    private static final Identifier SPRITE = Identifier.fromNamespaceAndPath("tianshu", "console");
    private final AbstractWidget anchor;

    /**
     * The icon-only square next to the anchor button.
     *
     * <p>26.4 replaced the old {@code CenteredIcon} subclass with a display state on the sprite button itself, so the
     * shape this wants — a square that draws nothing but its sprite, centred — is now stated rather than inherited.
     * The last argument is the loading animation after a press: an entry that opens a screen must not spin.</p>
     */
    ConsoleMenuButton(AbstractWidget anchor, Runnable open) {
        super(SIZE, SIZE, SIZE, SIZE, TITLE, new ScaledWidgetSprites(SPRITE, ICON, ICON),
                SpriteIconButton.DisplayState.ICON_ONLY, button -> open.run(), Tooltip.create(TITLE),
                supplier -> supplier.get(), false);
        this.anchor = anchor;
    }

    public static void install(Screen screen, Consumer<AbstractWidget> addWidget, Runnable open) {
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
            if (child instanceof AbstractWidget widget && widget.isVisible()
                    && widget instanceof Button button && target.equals(button.getMessage())) {
                ConsoleMenuButton entry = new ConsoleMenuButton(widget, open);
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
        int x = anchor.getRight() + GAP;
        int y = anchor.getY() + (anchor.getHeight() - SIZE) / 2;
        if (!fits(x, y, width, height, widgets)) {
            x = width - SIZE - GAP;
            y = GAP;
            if (!fits(x, y, width, height, widgets)) {
                setVisible(false);
                active = false;
                return;
            }
        }
        // 26.4 keeps the position in two pieces; there is no setPosition(int, int) to call any more.
        setX(x);
        setY(y);
        active = anchor.isVisible();
        setVisible(anchor.isVisible());
    }

    private boolean fits(int x, int y, int width, int height, Iterable<? extends GuiEventListener> widgets) {
        if (x < 0 || y < 0 || x + SIZE > width || y + SIZE > height) return false;
        for (var child : widgets) {
            if (child instanceof AbstractWidget widget && widget != this && widget.isVisible()
                    && x < widget.getRight() + GAP && x + SIZE + GAP > widget.getX()
                    && y < widget.getBottom() + GAP && y + SIZE + GAP > widget.getY()) {
                return false;
            }
        }
        return true;
    }
}
