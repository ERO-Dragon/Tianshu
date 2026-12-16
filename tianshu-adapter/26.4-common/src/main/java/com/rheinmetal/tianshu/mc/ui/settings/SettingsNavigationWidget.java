package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.mc.ui.UiMouse;

import com.rheinmetal.tianshu.client.settings.model.ModuleSettingsCategory;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.IntSupplier;
import java.util.function.IntConsumer;
import com.rheinmetal.tianshu.client.settings.layout.ScrollState;

final class SettingsNavigationWidget extends AbstractWidget {
    private static final int ITEM_HEIGHT = 24;
    private final List<ModuleSettingsCategory> categories;
    private final List<Component> titles;
    private final String selectedModuleId;
    private final Consumer<ModuleSettingsCategory> onSelect;
    private final Predicate<String> dirtyModules;
    private final SettingsScrollbar.Drag drag;
    private final IntSupplier offset;
    private final IntConsumer setOffset;

    SettingsNavigationWidget(int x, int y, int width, int height, List<ModuleSettingsCategory> categories, String selectedModuleId, Consumer<ModuleSettingsCategory> onSelect, Predicate<String> dirtyModules,
                             SettingsScrollbar.Drag drag, IntSupplier offset, IntConsumer setOffset) {
        super(x, y, width, height, Component.empty());
        this.drag = drag;
        this.offset = offset;
        this.setOffset = setOffset;
        this.categories = categories;
        List<Component> resolved = new ArrayList<>(categories.size());
        for (ModuleSettingsCategory category : categories) {
            // A translatable component still re-resolves when drawn; only the construction is cached.
            resolved.add(UiTexts.toComponent(category.title()));
        }
        this.titles = List.copyOf(resolved);
        this.selectedModuleId = selectedModuleId;
        this.onSelect = onSelect;
        this.dirtyModules = dirtyModules == null ? moduleId -> false : dirtyModules;
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor guiGraphics) {
        ScrollState scroll = scroll();
        int visible = scroll.viewportHeight();
        int start = scroll.offset();
        SettingsScrollbar bar = scrollbar(scroll);
        int rowRight = bar.contentRight();
        for (int i = 0; i < visible && start + i < categories.size(); i++) {
            ModuleSettingsCategory category = categories.get(start + i);
            int itemY = getY() + i * ITEM_HEIGHT;
            boolean selected = category.moduleId().equals(selectedModuleId);
            boolean dirty = dirtyModules.test(category.moduleId());
            boolean hovered = guiGraphics.mouseX() >= getX() + 2 && guiGraphics.mouseX() < rowRight
                    && guiGraphics.mouseY() >= itemY && guiGraphics.mouseY() < itemY + ITEM_HEIGHT;
            int bg = selected ? 0x80333333 : hovered ? 0x33000000 : 0x00000000;
            if (bg != 0) {
                guiGraphics.fill(getX() + 2, itemY + 2, rowRight, itemY + ITEM_HEIGHT - 2, bg);
            }
            int textX = getX() + 8;
            if (dirty) {
                guiGraphics.fill(getX() + 4, itemY + 10, getX() + 7, itemY + 13, 0xFFFFCC33);
                textX += 6;
            }
            var font = Minecraft.getInstance().font;
            int labelWidth = Math.max(0, rowRight - 6 - textX);
            var label = font.substrByWidth(titles.get(start + i), labelWidth);
            guiGraphics.text(font, Language.getInstance().getVisualOrder(label), textX, itemY + 8,
                    selected ? 0xFFFFFFFF : 0xFFE0E0E0, false);
        }
        bar.draw(guiGraphics);
    }

    private SettingsScrollbar scrollbar(ScrollState scroll) {
        return new SettingsScrollbar(getX() + getWidth() - 2, getY() + 3, getHeight() - 6, scroll);
    }

    private ScrollState scroll() {
        return new ScrollState(0, categories.size(), Math.max(1, getHeight() / ITEM_HEIGHT)).withOffset(offset.getAsInt());
    }

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        double mouseX = event.x();
        double mouseY = event.y();
        int button = event.button();
        if (!isMouseOver(mouseX, mouseY)) {
            return false;
        }
        ScrollState scroll = scroll();
        if (!UiMouse.isLeft(button)) return false;
        SettingsScrollbar bar = scrollbar(scroll);
        if (drag.press(bar, mouseX, mouseY, setOffset)) return true;
        if (mouseX < getX() + 2 || mouseX >= bar.contentRight()) return false;
        int index = scroll.offset() + (int) ((mouseY - getY()) / ITEM_HEIGHT);
        if (index >= 0 && index < categories.size()) {
            onSelect.accept(categories.get(index));
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (!isMouseOver(mouseX, mouseY)) {
            return false;
        }
        ScrollState scroll = scroll();
        setOffset.accept(scroll.withOffset(scroll.offset() - (int) Math.signum(verticalAmount)).offset());
        return true;
    }

    @Override
    protected void updateWidgetNarration(net.minecraft.client.gui.narration.NarrationElementOutput narrationElementOutput) {
    }
}
