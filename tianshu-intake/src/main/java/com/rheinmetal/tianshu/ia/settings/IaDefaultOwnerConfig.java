package com.rheinmetal.tianshu.ia.settings;

import com.rheinmetal.tianshu.api.config.ModuleConfigStore;

import java.util.Objects;

/**
 * The persisted default-owner choice.
 *
 * <p>Kept as two keys — "off" and "which participant" — so that turning the default owner off does not have to
 * erase the participant the player picked, and so that "never configured" stays distinguishable from "off". A
 * picked module that is currently not installed keeps its key: the choice comes back with the module, it just has
 * no effect while the module is away.</p>
 *
 * <p>The participant key stores a {@code moduleId:participantId} selection. A value saved before that
 * encoding is a bare participant id and is still read as "the only candidate with this id".</p>
 */
public final class IaDefaultOwnerConfig implements IaDefaultOwnerSettings {
    private static final String KEY_DISABLED = "defaultOwnerDisabled";
    private static final String KEY_PARTICIPANT = "defaultOwnerParticipantId";
    /** The speech module used to be {@code module.asr}; a saved selection still carries that prefix. */
    private static final String LEGACY_PARTICIPANT_PREFIX = "module.asr:";
    private static final String RENAMED_PARTICIPANT_PREFIX = "module.intake:";

    private final ModuleConfigStore store;

    public IaDefaultOwnerConfig(ModuleConfigStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    @Override
    public boolean isDisabled() {
        return store.getBoolean(KEY_DISABLED, false);
    }

    @Override
    public String selection() {
        String stored = store.getString(KEY_PARTICIPANT, "");
        if (!stored.startsWith(LEGACY_PARTICIPANT_PREFIX)) {
            return stored;
        }
        String migrated = RENAMED_PARTICIPANT_PREFIX + stored.substring(LEGACY_PARTICIPANT_PREFIX.length());
        store.setString(KEY_PARTICIPANT, migrated);
        store.save();
        return migrated;
    }

    /** Points the default owner at the given selection, or at nobody when it is blank. */
    public void select(String selection) {
        String chosen = selection == null ? "" : selection.trim();
        store.setBoolean(KEY_DISABLED, chosen.isEmpty());
        store.setString(KEY_PARTICIPANT, chosen);
        store.save();
    }
}