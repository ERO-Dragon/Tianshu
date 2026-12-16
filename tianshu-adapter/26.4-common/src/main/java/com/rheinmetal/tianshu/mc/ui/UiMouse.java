package com.rheinmetal.tianshu.mc.ui;

import com.mojang.blaze3d.platform.InputConstants;

/**
 * Which mouse button a click event is about.
 *
 * <p>26.3 replaced GLFW with SDL3, and the button numbering came with it: buttons now count from one, so the left
 * button is {@code 1} where it used to be {@code 0} — {@code MouseHandler} itself keys left/middle/right off 1, 2 and
 * 3. A handler that still compares against zero silently ignores every click, which is why this is asked in one place
 * instead of being spelled out in each one.</p>
 */
public final class UiMouse {

    private UiMouse() {
    }

    /** Whether this event is the left button — the one every handler in the adapter means by a click. */
    public static boolean isLeft(int button) {
        return button == InputConstants.MOUSE_BUTTON_LEFT;
    }
}
