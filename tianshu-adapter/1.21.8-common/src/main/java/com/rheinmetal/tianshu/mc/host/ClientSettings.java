package com.rheinmetal.tianshu.mc.host;

import com.rheinmetal.tianshu.client.host.settings.ClientAudioSettingsPort;
import com.rheinmetal.tianshu.client.host.settings.ClientPackSettingsPort;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Client preferences backed by vanilla sound options and the active resource pack repository. */
public final class ClientSettings implements ClientAudioSettingsPort, ClientPackSettingsPort {

    @Override
    public List<Channel> channels() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.options == null) {
            return List.of();
        }
        List<Channel> channels = new ArrayList<>();
        for (SoundSource source : SoundSource.values()) {
            var option = minecraft.options.getSoundSourceOptionInstance(source);
            if (option == null) {
                continue;
            }
            channels.add(new Channel(source.getName(), label(source.getName()), percent(option.get())));
        }
        return channels;
    }

    @Override
    public boolean setVolume(String channel, int percent) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.options == null || channel == null) {
            return false;
        }
        String wanted = channel.trim().toLowerCase(Locale.ROOT);
        for (SoundSource source : SoundSource.values()) {
            if (!source.getName().equals(wanted)) {
                continue;
            }
            var option = minecraft.options.getSoundSourceOptionInstance(source);
            if (option == null) {
                return false;
            }
            option.set(Math.max(0, Math.min(100, percent)) / 100.0D);
            minecraft.options.save();
            return true;
        }
        return false;
    }

    @Override
    public List<Pack> packs() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.options == null) {
            return List.of();
        }
        var repository = minecraft.getResourcePackRepository();
        Set<String> selected = Set.copyOf(repository.getSelectedIds());
        List<Pack> packs = new ArrayList<>();
        // NeoForge excludes hidden child packs from the IDs exposed to the pack selection screen.
        for (String id : repository.getAvailableIds()) {
            var pack = repository.getPack(id);
            packs.add(new Pack(id, pack.getTitle().getString(), selected.contains(id), pack.isRequired()));
        }
        return packs;
    }

    @Override
    public boolean setEnabled(String packId, boolean enabled) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.options == null || packId == null || packId.isBlank()) {
            return false;
        }
        String wanted = packId.trim();
        var repository = minecraft.getResourcePackRepository();
        var pack = repository.getPack(wanted);
        if (pack == null || !repository.getAvailableIds().contains(wanted) || (pack.isRequired() && !enabled)) {
            return false;
        }
        if (repository.getSelectedIds().contains(wanted) == enabled) {
            return true;
        }
        boolean changed = enabled ? repository.addPack(wanted) : repository.removePack(wanted);
        if (changed) {
            minecraft.options.updateResourcePacks(repository);
        }
        return changed;
    }

    private static int percent(double fraction) {
        return (int) Math.round(Math.max(0.0D, Math.min(1.0D, fraction)) * 100.0D);
    }

    private static String label(String sourceName) {
        return Component.translatable("soundCategory." + sourceName).getString();
    }
}
