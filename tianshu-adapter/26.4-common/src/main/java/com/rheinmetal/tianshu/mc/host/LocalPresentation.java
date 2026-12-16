package com.rheinmetal.tianshu.mc.host;

import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.diagnostics.ClientDiagnosticMessage;
import com.rheinmetal.tianshu.client.diagnostics.ClientDiagnosticMessageSink;
import com.rheinmetal.tianshu.client.host.ClientPresentationPort;
import com.rheinmetal.tianshu.mc.ui.settings.UiTexts;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;

/**
 * The client's local presentation primitives, implemented on vanilla overlays.
 *
 * <p>Diagnostic messages may arrive on a worker thread. All other calls come from the client thread.</p>
 */
public final class LocalPresentation implements ClientPresentationPort, ClientDiagnosticMessageSink {

    @Override
    public void publish(ClientDiagnosticMessage message) {
        Minecraft minecraft = Minecraft.getInstance();
        if (message != null && minecraft != null) {
            minecraft.execute(() -> chat(UiText.key(message.translationKey(), message.arguments().toArray())));
        }
    }

    @Override
    public void chat(UiText text) {
        Minecraft minecraft = Minecraft.getInstance();
        if (text != null && minecraft != null && minecraft.player != null) {
            // The flag indicates server origin. Local feedback must stay out of the server chat log.
            minecraft.gui.chatListener().handleSystemMessage(UiTexts.toComponent(text), false);
        }
    }

    @Override
    public void actionBar(UiText text) {
        Minecraft minecraft = Minecraft.getInstance();
        if (text != null && minecraft != null && minecraft.player != null) {
            minecraft.player.sendOverlayMessage(UiTexts.toComponent(text));
        }
    }

    @Override
    public void toast(UiText title, UiText description) {
        if (title == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.gui.toastManager() == null) {
            return;
        }
        Component body = description == null ? Component.empty() : UiTexts.toComponent(description);
        minecraft.gui.toastManager().addToast(new SystemToast(
                SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                UiTexts.toComponent(title),
                body
        ));
    }

    @Override
    public void title(UiText title, UiText subtitle, int fadeInTicks, int stayTicks, int fadeOutTicks) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.gui == null) {
            return;
        }
        minecraft.gui.hud.setTimes(Math.max(0, fadeInTicks), Math.max(0, stayTicks), Math.max(0, fadeOutTicks));
        minecraft.gui.hud.setTitle(title == null ? Component.empty() : UiTexts.toComponent(title));
        minecraft.gui.hud.setSubtitle(subtitle == null ? Component.empty() : UiTexts.toComponent(subtitle));
    }

    @Override
    public void playSound(String soundId, float volume, float pitch) {
        if (soundId == null || soundId.isBlank()) {
            return;
        }
        Identifier key = Identifier.tryParse(soundId.trim());
        if (key == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getSoundManager() == null) {
            return;
        }
        // 26.4 plays sounds through a Holder: a variable-range event is one the code owns, so it is wrapped here
        // rather than looked up in a registry.
        SoundEvent event = SoundEvent.createVariableRangeEvent(key);
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(net.minecraft.core.Holder.direct(event), Math.max(0.0F, volume), pitch));
    }
}
