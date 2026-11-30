package com.rheinmetal.tianshu.mc.ui.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudAnchorView;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Bounds;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Element;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Limits;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/** A single translucent overlay on the world. Each feature owns its draft and its layout. */
public final class HudAnchorEditorScreen extends Screen {
    public static final HudLayoutEditor EDITOR = new HudLayoutEditor() {
        @Override
        public void openLayout(List<Element> elements) {
            Minecraft client = Minecraft.getInstance();
            client.setScreen(new HudAnchorEditorScreen(client.screen, elements));
        }

        @Override
        public void open(HudAnchorView view) {
            openLayout(List.of(new Anchor(view)));
        }
    };

    private final Screen parent;
    private final List<Element> elements;
    private Element selected;
    private HudDrag drag;

    private HudAnchorEditorScreen(Screen parent, List<Element> elements) {
        super(Component.translatable("tianshu.gui.hud.anchor_editor.title"));
        this.parent = parent;
        this.elements = List.copyOf(elements);
    }

    @Override
    protected void init() {
        drag = null;
        int buttonWidth = 92;
        int buttonHeight = 20;
        int gap = 8;
        int left = (width - buttonWidth * 2 - gap) / 2;
        int top = height - 36;
        addRenderableWidget(Button.builder(
                Component.translatable("tianshu.gui.settings.action.close"),
                button -> onClose()
        ).pos(left, top).size(buttonWidth, buttonHeight).build());
        addRenderableWidget(Button.builder(
                Component.translatable("tianshu.gui.settings.action.save"),
                button -> {
                    elements.forEach(Element::apply);
                    onClose();
                }
        ).pos(left + buttonWidth + gap, top).size(buttonWidth, buttonHeight).build());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0x30000000);
        for (Element element : elements) {
            Bounds box = element.resolve(width, height);
            int x = (int) Math.round(box.left());
            int y = (int) Math.round(box.top());
            int w = (int) Math.round(box.right()) - x;
            int h = (int) Math.round(box.bottom()) - y;
            int color = element == selected ? 0xFFFFFFFF : 0xFF89D9E8;
            graphics.fill(x, y, x + w, y + h, 0x2851B4C4);
            graphics.renderOutline(x, y, w, h, color);
            if (element.resizable()) drawHandles(graphics, x, y, w, h, color);
            graphics.drawString(font, Component.translatable(element.labelKey()), x, Math.max(0, y - font.lineHeight - 2), color);
        }
        graphics.drawCenteredString(font, title, width / 2, 8, 0xFFFFFFFF);
        graphics.drawCenteredString(font, Component.translatable("tianshu.gui.hud.anchor_editor.description"),
                width / 2, 22, 0xFFE1EDF0);
        for (GuiEventListener child : children()) {
            if (child instanceof Renderable renderable) renderable.render(graphics, mouseX, mouseY, partialTick);
        }
    }

    private static void drawHandles(GuiGraphics graphics, int x, int y, int w, int h, int color) {
        for (int column = 0; column < 3; column++) {
            for (int row = 0; row < 3; row++) {
                if (row == 1 && column == 1) continue;
                int hx = x + (w - 1) * column / 2;
                int hy = y + (h - 1) * row / 2;
                graphics.fill(hx - 1, hy - 1, hx + 2, hy + 2, color);
            }
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (super.mouseClicked(x, y, button)) return true;
        if (button != 0) return false;
        for (Element element : elements.reversed()) {
            drag = HudDrag.hit(element.resolve(width, height), x, y, element.resizable());
            if (drag != null) {
                selected = element;
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (button != 0 || drag == null) return super.mouseDragged(x, y, button, dx, dy);
        Bounds next = drag.at(x, y, selected.limits(width, height), width, height);
        if (!next.equals(selected.resolve(width, height))) selected.update(next, width, height);
        return true;
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (button != 0 || drag == null) return super.mouseReleased(x, y, button);
        mouseDragged(x, y, button, 0, 0);
        drag = null;
        return true;
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    /** Existing position-only clients keep their own default-anchor convention. */
    private static final class Anchor implements Element {
        private final HudAnchorView view;
        private double x, y;

        Anchor(HudAnchorView view) {
            this.view = view;
            x = view.normalizedX();
            y = view.normalizedY();
        }

        public String labelKey() { return "tianshu.gui.hud.anchor_editor.anchor"; }
        public boolean resizable() { return false; }
        public Bounds resolve(int w, int h) {
            var point = view.resolve(x, y, w, h);
            double size = point.sizePixels();
            return new Bounds(point.centreX() - size / 2, point.centreY() - size / 2, size, size);
        }
        public Limits limits(int w, int h) { return new Limits(0, w, 0, h, true); }
        public void update(Bounds box, int w, int h) {
            x = (box.left() + box.width() / 2) / w;
            y = (box.top() + box.height() / 2) / h;
        }
        public void apply() { view.apply(x, y); }
    }
}
