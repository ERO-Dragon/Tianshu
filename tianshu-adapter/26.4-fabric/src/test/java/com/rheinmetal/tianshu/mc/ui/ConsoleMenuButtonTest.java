package com.rheinmetal.tianshu.mc.ui;

import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

final class ConsoleMenuButtonTest {

    @Test
    void entryUsesSpaceBeyondTheOriginalRowAndFollowsTheAnchorOnResize() {
        Button anchor = Button.builder(Component.empty(), ignored -> {}).bounds(30, 48, 204, 20).build();
        int right = anchor.getRight();
        AtomicBoolean opened = new AtomicBoolean();
        ConsoleMenuButton entry = new ConsoleMenuButton(anchor, () -> opened.set(true));

        entry.place(640, 360, List.of(anchor, entry));
        assertEquals(204, anchor.getWidth());
        assertEquals(right + 4, entry.getX());
        assertEquals(20, entry.getWidth());
        assertEquals(entry.getWidth(), entry.getHeight());
        assertEquals(anchor.getRight() + 4, entry.getX());
        anchor.setPosition(90, 70);
        entry.place(640, 360, List.of(anchor, entry));
        assertEquals(anchor.getY(), entry.getY());
        // 26.4 answers isMouseOver by asking the client which input device was used last, and there is no client in a
        // unit test; the placement question is the same one, asked of the bounds the button ends up with.
        int inside = anchor.getRight() + 5;
        int outside = anchor.getRight() + 1;
        assertTrue(entry.getX() <= inside && inside < entry.getRight()
                && entry.getY() <= 71 && 71 < entry.getBottom(), "a point past the gap is on the button");
        assertTrue(outside < entry.getX(), "the gap itself belongs to neither button");
        entry.onPress(TestInput.leftClick());
        assertTrue(opened.get());
    }

    @Test
    void occupiedOrNarrowRowsOnlyMoveTheConsoleButton() {
        Button sounds = Button.builder(Component.empty(), ignored -> {}).bounds(158, 62, 150, 20).build();
        Button neighbour = Button.builder(Component.empty(), ignored -> {}).bounds(312, 62, 20, 20).build();
        Button corner = Button.builder(Component.empty(), ignored -> {}).bounds(296, 4, 20, 20).build();
        ConsoleMenuButton entry = new ConsoleMenuButton(sounds, () -> {});
        entry.place(400, 240, List.of(sounds, neighbour, entry));
        assertEquals(376, entry.getX());
        entry.place(320, 240, List.of(sounds, entry));
        assertEquals(296, entry.getX());
        assertEquals(4, entry.getY());
        entry.place(320, 240, List.of(sounds, corner, entry));
        assertFalse(entry.isVisible());
        assertFalse(entry.active);
        entry.place(400, 240, List.of(sounds, entry));
        assertTrue(entry.isVisible());
        assertEquals(312, entry.getX());
        assertEquals(158, sounds.getX());
        assertEquals(150, sounds.getWidth());
        assertEquals(312, neighbour.getX());
    }
}
