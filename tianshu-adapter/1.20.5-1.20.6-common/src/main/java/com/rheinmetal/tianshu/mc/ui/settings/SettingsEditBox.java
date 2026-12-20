package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.settings.layout.SettingsLayoutMetrics;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;

/** A single-line setting uses the same input limit on the page and in a layer. */
final class SettingsEditBox extends EditBox {
    private static final int INPUT_LIMIT = 512;
    private boolean syncing;

    SettingsEditBox(Font font, int x, int y, int width, Component label, String initial, Consumer<String> setter) {
        super(font, x, y, width, SettingsLayoutMetrics.CONTROL_HEIGHT, label);
        setMaxLength(INPUT_LIMIT);
        syncValue(initial);
        setResponder(value -> {
            if (!syncing && setter != null) {
                setter.accept(value);
            }
        });
    }

    /** Vanilla also calls the responder for programmatic changes. Only user edits may update the model. */
    void syncValue(String current) {
        String next = current == null ? "" : current;
        if (next.equals(getValue())) {
            return;
        }
        syncing = true;
        try {
            // A longer value from a configuration file must remain intact when opened for editing.
            setMaxLength(Math.max(INPUT_LIMIT, next.length()));
            setValue(next);
        } finally {
            syncing = false;
        }
    }
}
