package com.rheinmetal.tianshu.mc.ui.hud;

import com.rheinmetal.tianshu.mc.ui.UiMouse;

import com.rheinmetal.tianshu.api.client.host.hud.HudAnchorView;
import com.rheinmetal.tianshu.api.client.host.hud.HudFrameContext;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Adjustment;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Bounds;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Element;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Limits;
import net.minecraft.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * A single translucent overlay on the world. Each feature owns its draft and its layout.
 *
 * <p>The editor shows what the feature would actually draw, not a box with a caption: the feature renders its own
 * element through the HUD surface, so the player judges font size and bubble size here, at the size they will get.
 * Numbers that only make sense next to that picture (font scale, opacity, how long a message stays) are edited in a
 * panel over the element while it is selected, instead of in the settings list, where the same number says nothing.</p>
 */
public final class HudAnchorEditorScreen extends Screen {
    private static final int PANEL_WIDTH = 184;
    private static final int PANEL_MARGIN = 8;
    private static final int PANEL_HEADER = 20;
    private static final int ROW_HEIGHT = 24;

    static HudLayoutEditor editor(HudSurfaceRenderer surface) {
        return new HudLayoutEditor() {
            @Override
            public void openLayout(List<Element> elements) {
                Minecraft client = Minecraft.getInstance();
                client.gui.setScreen(new HudAnchorEditorScreen(client.gui.screen(), elements, surface));
            }

            @Override
            public void open(HudAnchorView view) {
                openLayout(List.of(new Anchor(view)));
            }
        };
    }

    private final Screen parent;
    private final List<Element> elements;
    private final HudSurfaceRenderer surface;
    private Element selected;
    private HudDrag drag;
    private int adjustingIndex = -1;
    private Element adjustingElement;

    private HudAnchorEditorScreen(Screen parent, List<Element> elements, HudSurfaceRenderer surface) {
        super(Component.translatable("tianshu.gui.hud.anchor_editor.title"));
        this.parent = parent;
        this.surface = surface;
        this.elements = List.copyOf(elements);
    }

    @Override
    protected void init() {
        drag = null;
        adjustingIndex = -1;
        adjustingElement = null;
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
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        long wall = System.currentTimeMillis();
        graphics.fill(0, 0, width, height, 0x30000000);
        // One binding per frame: the previews below draw through the same surface the HUD uses, so a feature never
        // needs a second renderer that could disagree with the real one.
        surface.bind(graphics, font, new HudFrameContext(Util.getMillis(), wall, width, height),
                minecraft.getWindow().getGuiScale());
        for (Element element : elements) {
            Bounds box = element.resolve(width, height);
            int x = (int) Math.round(box.left());
            int y = (int) Math.round(box.top());
            int w = (int) Math.round(box.right()) - x;
            int h = (int) Math.round(box.bottom()) - y;
            int color = element == selected ? 0xFFFFFFFF : 0xFF89D9E8;
            graphics.fill(x, y, x + w, y + h, 0x2851B4C4);
            element.renderPreview(surface, box, wall);
            graphics.outline(x, y, w, h, color);
            if (element.resizable()) drawHandles(graphics, x, y, w, h, color);
            graphics.text(font, Component.translatable(element.labelKey()), x, Math.max(0, y - font.lineHeight - 2), color);
        }
        List<Adjustment> rows = adjustmentsOf(selected);
        if (!rows.isEmpty()) drawAdjustPanel(graphics, rows, mouseX, mouseY);
        graphics.centeredText(font, title, width / 2, 8, 0xFFFFFFFF);
        graphics.centeredText(font, Component.translatable("tianshu.gui.hud.anchor_editor.description"),
                width / 2, 22, 0xFFE1EDF0);
        for (GuiEventListener child : children()) {
            if (child instanceof Renderable renderable) renderable.extractRenderState(graphics, mouseX, mouseY, partialTick);
        }
    }

    private List<Adjustment> adjustmentsOf(Element element) {
        return element == null ? List.of() : element.adjustments(width, height);
    }

    private static void drawHandles(GuiGraphicsExtractor graphics, int x, int y, int w, int h, int color) {
        for (int column = 0; column < 3; column++) {
            for (int row = 0; row < 3; row++) {
                if (row == 1 && column == 1) continue;
                int hx = x + (w - 1) * column / 2;
                int hy = y + (h - 1) * row / 2;
                graphics.fill(hx - 1, hy - 1, hx + 2, hy + 2, color);
            }
        }
    }

    private int panelLeft() {
        return width - PANEL_WIDTH - PANEL_MARGIN;
    }

    private int panelTop() {
        return 42;
    }

    private int rowTop(int index) {
        return panelTop() + PANEL_HEADER + index * ROW_HEIGHT;
    }

    private int trackLeft() {
        return panelLeft() + 8;
    }

    private int trackWidth() {
        return PANEL_WIDTH - 16;
    }

    private void drawAdjustPanel(GuiGraphicsExtractor graphics, List<Adjustment> rows, int mouseX, int mouseY) {
        int left = panelLeft();
        int top = panelTop();
        int bottom = rowTop(rows.size()) + 6;
        graphics.fill(left, top, left + PANEL_WIDTH, bottom, 0xD90B1218);
        graphics.outline(left, top, PANEL_WIDTH, bottom - top, 0xFF89D9E8);
        graphics.text(font, Component.translatable(selected.labelKey()), left + 8, top + 6, 0xFFFFFFFF);
        for (int i = 0; i < rows.size(); i++) {
            Adjustment row = rows.get(i);
            int y = rowTop(i);
            graphics.text(font, Component.translatable(row.labelKey()), left + 8, y, 0xFFE1EDF0);
            String value = format(row);
            graphics.text(font, value, left + PANEL_WIDTH - 8 - font.width(value), y, 0xFF89D9E8);
            int trackY = y + 12;
            graphics.fill(trackLeft(), trackY, trackLeft() + trackWidth(), trackY + 4, 0xFF24343C);
            double fraction = Math.max(0.0, Math.min(1.0, row.fraction(row.current())));
            int knob = trackLeft() + (int) Math.round(trackWidth() * fraction);
            graphics.fill(trackLeft(), trackY, knob, trackY + 4, 0xFF51B4C4);
            graphics.fill(knob - 2, trackY - 3, knob + 3, trackY + 7, 0xFFFFFFFF);
        }
    }

    private static String format(Adjustment row) {
        double value = row.current();
        return row.integer() ? Long.toString(Math.round(value)) : String.format(java.util.Locale.ROOT, "%.2f", value);
    }

    /** The adjustment whose row contains {@code y}, or null. */
    private int adjustmentIndexAt(double x, double y, List<Adjustment> rows) {
        if (x < panelLeft() || x > panelLeft() + PANEL_WIDTH) return -1;
        for (int i = 0; i < rows.size(); i++) {
            int top = rowTop(i);
            if (y >= top && y < top + ROW_HEIGHT) return i;
        }
        return -1;
    }

    private void setFromPointer(Adjustment row, double x) {
        double fraction = (x - trackLeft()) / trackWidth();
        row.setter().accept(row.at(fraction));
    }

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        double x = event.x();
        double y = event.y();
        int button = event.button();
        if (super.mouseClicked(event, doubleClick)) return true;
        if (!UiMouse.isLeft(button)) return false;
        List<Adjustment> rows = adjustmentsOf(selected);
        int index = adjustmentIndexAt(x, y, rows);
        if (index >= 0) {
            adjustingIndex = index;
            adjustingElement = selected;
            setFromPointer(rows.get(index), x);
            return true;
        }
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
    public boolean mouseDragged(net.minecraft.client.input.MouseButtonEvent event, double dx, double dy) {
        double x = event.x();
        double y = event.y();
        int button = event.button();
        if (!UiMouse.isLeft(button)) return super.mouseDragged(event, dx, dy);
        if (adjustingIndex >= 0) {
            // Re-read the list: a slider that changes what the element draws must keep using live suppliers.
            List<Adjustment> rows = adjustmentsOf(adjustingElement);
            if (adjustingIndex < rows.size()) setFromPointer(rows.get(adjustingIndex), x);
            return true;
        }
        if (drag == null) return super.mouseDragged(event, dx, dy);
        Bounds next = drag.at(x, y, selected.limits(width, height), width, height);
        if (!next.equals(selected.resolve(width, height))) selected.update(next, width, height);
        return true;
    }

    @Override
    public boolean mouseReleased(net.minecraft.client.input.MouseButtonEvent event) {
        int button = event.button();
        if (!UiMouse.isLeft(button)) return super.mouseReleased(event);
        if (adjustingIndex >= 0) {
            adjustingIndex = -1;
            adjustingElement = null;
            return true;
        }
        if (drag == null) return super.mouseReleased(event);
        mouseDragged(event, 0, 0);
        drag = null;
        return true;
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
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
