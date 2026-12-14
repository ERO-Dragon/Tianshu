package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.api.text.UiText;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.components.AbstractWidget;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * What {@link VanillaModuleSettingsRenderer} needs from the page it draws into.
 *
 * <p>The renderer used to take the settings screen itself. 1.21.11 ended that: {@code Screen}'s constructor now reads
 * the client's font, so a screen cannot exist while no client does — which is exactly the situation a unit test is in.
 * Naming the few operations the renderer actually performs is what keeps the layout and the action bookkeeping
 * testable without a running game.</p>
 *
 * <p>Nothing here is about being a screen: the host only has to be able to take widgets, remember how to re-check the
 * action buttons, and answer where a scroll region sits.</p>
 */
interface SettingsRenderHost {

    /** Adds a widget that belongs to the page's own layer, below any popup. */
    void addSettingsWidget(AbstractWidget widget);

    /** Remembers a check the page re-runs on every tick, so a button's availability follows the game. */
    void trackActionState(Runnable update);

    /** Rebuilds the page from its model, after something the page itself cannot redraw. */
    void requestRebuildCurrentPage();

    /** Reports a failure the page has to show instead of dropping it on the floor. */
    void showActionFailure(RuntimeException exception);

    /** Opens a chooser for one setting; the page owns the popup, the renderer only names it. */
    <T> void openSelectionPanel(UiText title, List<T> values, T selected, Function<T, UiText> labeler,
                                Consumer<T> onSelect);

    /**
     * The page's own key-binding row: the input widget behind it edits through the screen it belongs to.
     *
     * @throws UnsupportedOperationException from a host that has no screen to offer, which is a host that was never
     *                                      asked to draw a key-binding row in the first place
     */
    AbstractWidget keyBindingRow(int x, int y, int width, KeyMapping mapping);

    /** The scroll offset already agreed for a region, so a rebuilt page keeps the reader's place. */
    int scrollOffsetFor(String regionId);

    /** Publishes a region's size and returns the offset it should start from. */
    int registerScrollRegion(String regionId, int contentHeight, int viewportHeight);
}
