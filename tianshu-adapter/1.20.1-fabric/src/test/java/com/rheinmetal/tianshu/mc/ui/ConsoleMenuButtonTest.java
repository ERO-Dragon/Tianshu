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
        // This generation has no getRight/setPosition: the right edge is x + width, and a move is two setters.
        int right = anchor.getX() + anchor.getWidth();
        AtomicBoolean opened = new AtomicBoolean();
        ConsoleMenuButton entry = new ConsoleMenuButton(anchor, () -> opened.set(true));

        entry.place(640, 360, List.of(anchor, entry));
        assertEquals(204, anchor.getWidth());
        assertEquals(right + 4, entry.getX());
        assertEquals(20, entry.getWidth());
        assertEquals(entry.getWidth(), entry.getHeight());
        assertEquals(anchor.getX() + anchor.getWidth() + 4, entry.getX());
        anchor.setX(90);
        anchor.setY(70);
        entry.place(640, 360, List.of(anchor, entry));
        assertEquals(anchor.getY(), entry.getY());
        assertTrue(entry.isMouseOver(anchor.getX() + anchor.getWidth() + 5, 71));
        assertFalse(entry.isMouseOver(anchor.getX() + anchor.getWidth() + 1, 71));
        entry.onPress();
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
        assertFalse(entry.visible);
        assertFalse(entry.active);
        entry.place(400, 240, List.of(sounds, entry));
        assertTrue(entry.visible);
        assertEquals(312, entry.getX());
        assertEquals(158, sounds.getX());
        assertEquals(150, sounds.getWidth());
        assertEquals(312, neighbour.getX());
    }
}
