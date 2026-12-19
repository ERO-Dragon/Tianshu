package com.rheinmetal.tianshu.client.settings.layout;

public final class SettingsLayout {
    private final SettingsViewport viewport;
    private final int originY;
    private int cursorY;
    private SettingsLayoutItem lastRow;

    public SettingsLayout(int originY, SettingsViewport viewport) {
        this.originY = originY;
        this.viewport = viewport;
        this.cursorY = originY;
    }

    public SettingsLayoutItem next(int height) {
        SettingsLayoutItem item = new SettingsLayoutItem(cursorY, viewport.translateY(cursorY), height, viewport.contains(cursorY, height));
        cursorY += height;
        return item;
    }

    public SettingsLayoutItem nextIntersecting(int height) {
        SettingsLayoutItem item = new SettingsLayoutItem(cursorY, viewport.translateY(cursorY), height, viewport.intersects(cursorY, height));
        cursorY += height;
        return item;
    }

    public SettingsLayoutItem row() {
        lastRow = nextIntersecting(SettingsLayoutMetrics.ROW_HEIGHT);
        return lastRow;
    }

    /** A nested list gets one viewport shared with its header, optionally aligned to a sibling column. */
    public SettingsLayoutItem catalogSlot(int sectionTop, int columnBottom) {
        int bottom = sectionTop + viewport.height();
        if (columnBottom > cursorY) {
            bottom = Math.min(bottom, columnBottom);
        }
        return nextIntersecting(Math.max(1, bottom - cursorY - SettingsLayoutMetrics.SECTION_PADDING));
    }

    public SettingsLayoutItem peekLastRow() {
        return lastRow == null ? row() : lastRow;
    }

    public void gap() {
        cursorY += SettingsLayoutMetrics.ROW_GAP;
        lastRow = null;
    }

    public void groupGap() {
        cursorY += SettingsLayoutMetrics.SECTION_GAP;
        lastRow = null;
    }

    public void sectionPadding() {
        cursorY += SettingsLayoutMetrics.SECTION_PADDING;
        lastRow = null;
    }

    public void advanceTo(int contentY) {
        cursorY = Math.max(cursorY, contentY);
        lastRow = null;
    }

    public int cursorY() {
        return cursorY;
    }

    public int contentHeight() {
        return Math.max(0, cursorY - originY);
    }
}


