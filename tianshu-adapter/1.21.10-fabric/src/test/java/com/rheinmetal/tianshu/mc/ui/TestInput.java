package com.rheinmetal.tianshu.mc.ui;

import net.minecraft.client.input.InputWithModifiers;

/**
 * The input a test presses a button with.
 *
 * <p>21.10 gave buttons the input that pressed them instead of a bare {@code onPress()}, so a test that wants to
 * "click" has to say what clicked. Nothing in these tests reads the input back: the button's own {@code active} flag is
 * what gates the press, and the assertion is about the callback it runs.</p>
 */
public final class TestInput {

    private static final InputWithModifiers LEFT_CLICK = new InputWithModifiers() {
        @Override
        public int input() {
            return 0;
        }

        @Override
        public int modifiers() {
            return 0;
        }
    };

    private TestInput() {
    }

    public static InputWithModifiers leftClick() {
        return LEFT_CLICK;
    }
}
