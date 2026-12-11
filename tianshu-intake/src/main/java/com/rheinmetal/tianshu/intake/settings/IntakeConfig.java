package com.rheinmetal.tianshu.intake.settings;

import com.rheinmetal.tianshu.api.config.ModuleConfigStore;
import com.rheinmetal.tianshu.intake.model.AsrModelInfo;
import com.rheinmetal.tianshu.intake.model.AsrModelManager;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Intake's own settings.
 *
 * <p>This module owns the keys, their defaults, where its models live, and — importantly — the policy
 * for which model to use when the player never picked one. That policy used to sit in the platform
 * config host, which meant the kernel grew a rule for every feature; it belongs where the models are.</p>
 */
public final class IntakeConfig implements IntakeConfiguration, IntakeSettingsAccess {

    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_SELECTED_MIC = "selectedMicName";
    private static final String KEY_HIGH_PASS = "highPassFilterEnabled";
    private static final String KEY_CUSTOM_MODEL = "customModelName";
    private static final String KEY_MAX_UTTERANCE_SECONDS = "maxUtteranceSeconds";

    private static final boolean DEFAULT_ENABLED = true;
    private static final String DEFAULT_SELECTED_MIC = "";
    private static final boolean DEFAULT_HIGH_PASS = true;
    /** Unlimited by default: holding the talk key is not supposed to truncate what the player says. */
    private static final int DEFAULT_MAX_UTTERANCE_SECONDS = 0;

    private final ModuleConfigStore store;
    private final Path dataDirectory;
    private final Supplier<String> languageCode;

    public IntakeConfig(ModuleConfigStore store, Path dataDirectory, Supplier<String> languageCode) {
        this.store = Objects.requireNonNull(store, "store");
        this.dataDirectory = Objects.requireNonNull(dataDirectory, "dataDirectory")
                .toAbsolutePath()
                .normalize();
        this.languageCode = languageCode == null ? () -> "" : languageCode;
    }

    @Override
    public boolean isAsrEnabled() {
        return store.getBoolean(KEY_ENABLED, DEFAULT_ENABLED);
    }

    @Override
    public void setAsrEnabled(boolean enabled) {
        store.setBoolean(KEY_ENABLED, enabled);
    }

    @Override
    public String getSelectedMicName() {
        return store.getString(KEY_SELECTED_MIC, DEFAULT_SELECTED_MIC);
    }

    @Override
    public void setSelectedMicName(String name) {
        store.setString(KEY_SELECTED_MIC, name == null ? "" : name);
    }

    @Override
    public boolean isAsrHighPassFilterEnabled() {
        return store.getBoolean(KEY_HIGH_PASS, DEFAULT_HIGH_PASS);
    }

    @Override
    public void setAsrHighPassFilterEnabled(boolean enabled) {
        store.setBoolean(KEY_HIGH_PASS, enabled);
    }

    @Override
    public Path getAsrBasePath() {
        return dataDirectory;
    }

    @Override
    public int getMaxUtteranceSeconds() {
        // 0 is the product default: a held key records until it is released. A positive value is an operator's own
        // guard, not something this module imposes.
        return Math.max(0, store.getInt(KEY_MAX_UTTERANCE_SECONDS, DEFAULT_MAX_UTTERANCE_SECONDS));
    }

    @Override
    public String getCustomAsrName() {
        String normalized = normalizeModelName(store.getString(KEY_CUSTOM_MODEL, ""));
        if (!normalized.isBlank()) {
            return normalized;
        }
        // Nothing was saved yet. Only a model that is actually on disk may stand in for the missing
        // choice: naming a catalog entry that was never downloaded is what used to open a fresh client
        // on a model it could not run.
        return defaultModelName();
    }

    @Override
    public void setCustomAsrName(String name) {
        store.setString(KEY_CUSTOM_MODEL, normalizeModelName(name));
    }

    @Override
    public void save() {
        store.save();
    }

    /**
     * The model the speech lane uses when the player never picked one.
     *
     * <p>Only a model that is already on disk may be named here: the catalog entry for the client
     * language, then any downloaded entry. A fallback to an entry that was never downloaded made a
     * fresh client open on a model it could not run and the settings page present it as the current
     * choice, so an empty name is the honest answer until the player downloads one.
     */
    private String defaultModelName() {
        Path modelRoot = modelRoot();
        AsrModelInfo downloaded = firstDownloadedModel(modelRoot, languageCode.get());
        if (downloaded == null) {
            downloaded = firstDownloadedModel(modelRoot, null);
        }
        return downloaded == null ? "" : downloaded.localKey();
    }

    private Path modelRoot() {
        return dataDirectory.resolve("model");
    }

    private AsrModelInfo firstDownloadedModel(Path modelRoot, String language) {
        for (AsrModelInfo info : catalogForLanguage(language)) {
            if (AsrModelManager.isModelDownloaded(info, modelRoot)) {
                return info;
            }
        }
        return null;
    }

    /** The catalog filtered by language, falling back to the whole catalog when nothing matches. */
    private List<AsrModelInfo> catalogForLanguage(String language) {
        List<AsrModelInfo> all = AsrModelManager.getAllModels();
        String prefix = languagePrefix(language);
        if (prefix.isEmpty()) {
            return all;
        }
        List<AsrModelInfo> matching = all.stream()
                .filter(info -> listsLanguage(info, prefix))
                .toList();
        return matching.isEmpty() ? all : matching;
    }

    /** Catalog entries store bare codes ("zh"), while the game reports a locale ("zh_cn"). */
    private static boolean listsLanguage(AsrModelInfo info, String prefix) {
        for (String lang : info.getLang()) {
            if (lang != null && lang.trim().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static String languagePrefix(String language) {
        if (language == null || language.isBlank()) {
            return "";
        }
        String normalized = language.trim().toLowerCase(Locale.ROOT);
        return normalized.length() >= 2 ? normalized.substring(0, 2) : normalized;
    }

    private static String normalizeModelName(String name) {
        if (name == null || name.isBlank()) {
            return "";
        }
        AsrModelInfo info = AsrModelManager.getModelByLocalKey(name.trim());
        return info == null ? "" : info.localKey();
    }
}
