package com.rheinmetal.tianshu.echo.settings;

import com.rheinmetal.tianshu.client.api.settings.SettingsButtonStyle;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElement;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElement.Select;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerModel;
import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.host.ClientFilePicker;
import com.rheinmetal.tianshu.client.host.ClientScheduler;
import com.rheinmetal.tianshu.echo.TtsVoiceLibraryService;
import com.rheinmetal.tianshu.echo.model.Zonos3VoicePresetStore;
import com.rheinmetal.tianshu.echo.model.Zonos3VoiceSettings;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3Config;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3Controls;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3ModelFiles;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3Voices;
import com.rheinmetal.tianshu.echo.voice.TtsReferenceAudioCheck;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

import static com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElements.*;
import static com.rheinmetal.tianshu.echo.settings.EchoSettingsRegistrySource.tts;

/** One client-thread draft per opening. Only the Save action publishes a snapshot to the outer settings session. */
final class Zonos3VoicePanel implements AutoCloseable {
    record Plan(Zonos3VoiceSettings voice, double speed, int speakerId) {}

    record Metadata(List<String> voices, Zonos3Controls controls, double maxSeconds) {
        static Metadata load(Path directory) throws IOException {
            Zonos3ModelFiles files = Zonos3ModelFiles.resolve(directory);
            var voices = Zonos3Voices.load(files.voices(Zonos3ModelFiles.VOICES_INDEX),
                    files.voices(Zonos3ModelFiles.VOICES_TENSORS));
            var controls = Zonos3Controls.loadForPanel(files.steering(Zonos3ModelFiles.STEERING_CONTROLS));
            return new Metadata(voices.names(), controls, Zonos3Config.load(files.config()).speaker().maxSeconds());
        }
    }

    private static final String CUSTOM = Zonos3VoiceSettings.CUSTOM;
    private static final String AUDIO = "audio";
    private static final String NO_SAMPLE = "__none__";

    private final ClientScheduler scheduler;
    private final TtsVoiceLibraryService library;
    private final Path directory;
    private final Zonos3VoicePresetStore presetStore;
    private final String defaultReference;
    private final TtsVoiceImportController importer;
    private final TtsPreviewController preview;
    private final String model;
    private final int speakerId;
    private final Map<String, Float> values;
    private String preset;
    private String presetName;
    private String basePreset;
    private String voiceId;
    private String referenceSample;
    private String previewText;
    private double speed;
    private boolean advanced;
    private String newPresetName = "";
    private String deleteConfirmation = "";
    private boolean presetBusy;
    private List<Zonos3VoicePresetStore.Preset> userPresets = List.of();

    private Metadata metadata;
    private List<SettingsLayerElement> rows = List.of(status("loading", () -> label("loading")));
    private TtsReferenceAudioCheck.Inspection inspection;
    private UiText notice;
    private volatile long inputRevision;
    private long importRevision;
    private boolean closed;

    Zonos3VoicePanel(String model, String defaultReference, Plan initial, String previewText,
                     TtsPreviewController preview, TtsVoiceLibraryService library, Path directory,
                     Path dataDirectory, ClientScheduler scheduler, ClientFilePicker picker) {
        this.model = model;
        this.defaultReference = defaultReference == null ? "" : defaultReference.trim();
        this.preview = preview;
        this.library = library;
        this.directory = directory;
        this.presetStore = new Zonos3VoicePresetStore(Objects.requireNonNull(dataDirectory, "dataDirectory"));
        this.scheduler = scheduler;
        this.importer = new TtsVoiceImportController(picker, scheduler, library::importVoiceSampleAsync,
                this::imported, () -> {});
        this.previewText = previewText;
        speed = initial.speed();
        speakerId = initial.speakerId();
        Zonos3VoiceSettings voice = initial.voice();
        preset = voice.preset();
        presetName = voice.presetName();
        basePreset = voice.basePreset();
        voiceId = voice.voiceId();
        referenceSample = voice.referenceSample();
        values = new LinkedHashMap<>(voice.controls());
    }

    SettingsLayerModel layer(Consumer<Plan> save, Runnable onClose) {
        return SettingsLayerModel.of(label("title"),
                form("voice", () -> rows),
                text("text", tts("option.preview_text"), tts("option.preview_text"), () -> previewText, this::setPreviewText),
                actions("listen",
                        action("preview", tts("action.preview_start"), this::canPreview, this::startPreview),
                        action("stop", tts("action.preview_stop"), preview::running, preview::stop)),
                status("status", this::statusText),
                actions("finish",
                        action("cancel", tts("action.cancel"), SettingsButtonStyle.NORMAL, alwaysEnabled(), () -> {}, true),
                        action("save", UiText.key("tianshu.gui.settings.action.save"), SettingsButtonStyle.PRIMARY,
                                this::ready, () -> {
                                    if (ready()) save.accept(new Plan(snapshot(), speed, speakerId));
                                }, true)))
                .closedBy(() -> {
                    close();
                    onClose.run();
                });
    }

    void load(Path modelDirectory) {
        library.submitIoTask(() -> {
            Metadata loaded;
            try {
                loaded = Metadata.load(modelDirectory);
            } catch (IOException | RuntimeException failure) {
                scheduler.execute(this::loadFailed);
                return;
            }
            List<Zonos3VoicePresetStore.Preset> stored;
            boolean storeFailed = false;
            try {
                stored = presetStore.load();
            } catch (IOException failure) {
                stored = List.of();
                storeFailed = true;
            }
            List<Zonos3VoicePresetStore.Preset> presets = stored;
            boolean failed = storeFailed;
            scheduler.execute(() -> initialize(loaded, presets, failed));
        }, () -> scheduler.execute(this::loadFailed));
    }

    private void loadFailed() {
        if (!closed) rows = List.of(status("error", () -> tts("failure.zonos3_model_incomplete")));
    }

    void initialize(Metadata loaded, List<Zonos3VoicePresetStore.Preset> stored, boolean storeFailed) {
        if (closed) return;
        metadata = loaded;
        userPresets = List.copyOf(stored);
        voiceId = knownVoice(voiceId);
        normalizeSelection();
        sanitizeValues();
        rebuild();
        if (storeFailed) notice = label("preset.load_failed");
    }

    private void normalizeSelection() {
        String userId = Zonos3VoiceSettings.userId(preset);
        if (!userId.isEmpty()) {
            Zonos3VoicePresetStore.Preset saved = userPreset(userId);
            if (saved != null) {
                adoptUserPreset(saved);
                return;
            }
            preset = CUSTOM;
            presetName = "";
        }
        if (!CUSTOM.equals(preset)) {
            Zonos3Controls.Preset choice = metadata.controls().preset(preset);
            if (choice != null) {
                adoptBuiltIn(choice);
                return;
            }
            preset = CUSTOM;
            presetName = "";
        }
        normalizeCustom();
    }

    private void normalizeCustom() {
        preset = CUSTOM;
        presetName = "";
        if (!basePreset.isEmpty()) {
            String voice = knownVoice(basePreset);
            if (voice.isEmpty()) {
                // Older custom states stored a preset id here; resolve that preset to the voice it was built on.
                Zonos3Controls.Preset legacy = metadata.controls().preset(basePreset);
                if (legacy != null && !legacy.referenceSample().isBlank()) {
                    basePreset = "";
                    voiceId = "";
                    referenceSample = legacy.referenceSample();
                    return;
                }
                voice = legacy == null ? "" : knownVoice(legacy.voice());
            }
            if (!voice.isEmpty()) {
                basePreset = voice;
                voiceId = voice;
                referenceSample = "";
                return;
            }
            basePreset = "";
        }
        if (referenceSample.isBlank()) {
            String voice = knownVoice(voiceId);
            if (!voice.isEmpty()) {
                basePreset = voice;
                voiceId = voice;
                return;
            }
        }
        // A custom clip is the identity; no built-in voice may be carried beside it.
        voiceId = "";
        if (referenceSample.isBlank() && !defaultReference.isEmpty()) {
            referenceSample = defaultReference;
        }
    }

    private void sanitizeValues() {
        Map<String, Float> compatible = metadata.controls().compatibleValues(values);
        values.clear();
        values.putAll(compatible);
    }

    private void adoptBuiltIn(Zonos3Controls.Preset choice) {
        preset = choice.id();
        presetName = "";
        basePreset = choice.id();
        voiceId = knownVoice(choice.voice());
        referenceSample = choice.referenceSample();
        values.clear();
        values.putAll(choice.values());
        advanced = false;
        deleteConfirmation = "";
        newPresetName = "";
    }

    private void adoptUserPreset(Zonos3VoicePresetStore.Preset saved) {
        preset = Zonos3VoiceSettings.userPreset(saved.id());
        presetName = saved.name();
        basePreset = saved.basePreset();
        voiceId = knownVoice(saved.voiceId());
        referenceSample = saved.referenceSample();
        values.clear();
        values.putAll(saved.controls());
        sanitizeValues();
        advanced = false;
        deleteConfirmation = "";
        newPresetName = "";
    }

    private void rebuild() {
        rebuild(true);
    }

    private void rebuild(boolean inputsChanged) {
        if (presetBusy) {
            rows = List.of(status("presetBusy", () -> label("preset.working")));
            return;
        }
        List<SettingsLayerElement> form = new ArrayList<>();
        form.add(new Select("preset", label("voice"), () -> preset, this::presetOptions, this::selectPreset,
                this::presetOptionLabel));
        if (!Zonos3VoiceSettings.userId(preset).isEmpty()) {
            String id = Zonos3VoiceSettings.userId(preset);
            boolean confirming = id.equals(deleteConfirmation);
            form.add(actions("presetManage",
                    action("deletePreset", confirming ? label("action.delete_preset.confirm")
                                    : label("action.delete_preset"), SettingsButtonStyle.DANGER,
                            this::canManagePresets, () -> requestDeletePreset(id), false)));
        }
        if (CUSTOM.equals(preset)) {
            addBaseRows(form);
            addAdvancedRows(form);
            addSavePresetRows(form);
        }
        form.add(slider("speed", tts("option.speed"), () -> speed, 0.5, 2.0, value -> {
            if (closed || presetBusy) return;
            speed = value;
            preview.stop();
        }));
        if (!hasAudio() && metadata != null && !metadata.voices().contains(voiceId)) {
            form.add(status("voiceCheck", () -> tts("failure.zonos3_voice_unknown")));
        }
        rows = List.copyOf(form);
        if (inputsChanged) inputChanged();
    }

    private List<String> presetOptions() {
        List<String> options = new ArrayList<>();
        if (metadata != null) metadata.controls().presets().forEach(choice -> options.add(choice.id()));
        userPresets.forEach(saved -> options.add(Zonos3VoiceSettings.userPreset(saved.id())));
        options.add(CUSTOM);
        return options;
    }

    private UiText presetOptionLabel(String id) {
        String userId = Zonos3VoiceSettings.userId(id);
        if (!userId.isEmpty()) {
            Zonos3VoicePresetStore.Preset saved = userPreset(userId);
            return label("preset.mine", saved == null ? userId : saved.name());
        }
        return CUSTOM.equals(id) ? label("preset.custom") : label("preset." + id);
    }

    private void selectPreset(String selection) {
        if (closed || presetBusy || metadata == null || selection == null || selection.equals(preset)
                || !presetOptions().contains(selection)) {
            return;
        }
        preview.stop();
        notice = null;
        deleteConfirmation = "";
        if (CUSTOM.equals(selection)) {
            preset = CUSTOM;
            presetName = "";
            basePreset = "";
            voiceId = "";
            referenceSample = defaultReference;
            values.clear();
            advanced = false;
            newPresetName = "";
            rebuild();
            return;
        }
        String userId = Zonos3VoiceSettings.userId(selection);
        if (!userId.isEmpty()) {
            Zonos3VoicePresetStore.Preset saved = userPreset(userId);
            if (saved == null) return;
            adoptUserPreset(saved);
        } else {
            Zonos3Controls.Preset choice = metadata.controls().preset(selection);
            if (choice == null) return;
            adoptBuiltIn(choice);
        }
        rebuild();
    }

    private void addBaseRows(List<SettingsLayerElement> form) {
        form.add(new Select("base", label("base"), () -> customAudio() ? AUDIO : voiceId,
                this::baseOptions, this::selectBase,
                id -> AUDIO.equals(id) ? label("base.audio") : UiText.literal(id)));
        if (customAudio()) {
            addSampleRows(form);
        }
    }

    private List<String> baseOptions() {
        List<String> options = new ArrayList<>();
        if (metadata != null) options.addAll(metadata.voices());
        options.add(AUDIO);
        return options;
    }

    private void selectBase(String selection) {
        if (closed || presetBusy || metadata == null || !CUSTOM.equals(preset) || selection == null) {
            return;
        }
        String current = customAudio() ? AUDIO : voiceId;
        if (selection.equals(current)) return;
        preview.stop();
        notice = null;
        if (AUDIO.equals(selection)) {
            basePreset = "";
            voiceId = "";
            if (referenceSample.isBlank()) referenceSample = defaultReference;
            values.clear();
            advanced = false;
        } else {
            String voice = knownVoice(selection);
            if (voice.isEmpty()) return;
            basePreset = voice;
            voiceId = voice;
            referenceSample = "";
        }
        rebuild();
    }

    private void addSampleRows(List<SettingsLayerElement> form) {
        form.add(new Select("sample", label("reference"),
                () -> sample().isBlank() ? NO_SAMPLE : sample(), this::sampleOptions,
                this::selectSample, name -> NO_SAMPLE.equals(name) ? UiText.key("tianshu.gui.common.not_selected") : UiText.literal(name)));
        form.add(actions("audio",
                action("import", tts("action.voice_import"), this::canAcquire, this::importSample),
                action("library", tts("action.voice_folder"), alwaysEnabled(), this::openLibrary)));
    }

    private void addAdvancedRows(List<SettingsLayerElement> form) {
        form.add(actions("advancedToggle",
                action("advanced", advanced ? label("advanced.close")
                                : label(hasAdjustments() ? "advanced.open.adjusted" : "advanced.open"),
                        alwaysEnabled(), () -> {
                            if (closed || presetBusy) return;
                            advanced = !advanced;
                            rebuild(false);
                        })));
        if (!advanced) return;
        form.add(status("advancedStatus", this::advancedStatus));
        List<Zonos3Controls.Axis> axes = metadata.controls().axes();
        List<Zonos3Controls.Axis> identity = axes.stream().filter(Zonos3Controls.Axis::affectsIdentity).toList();
        List<Zonos3Controls.Axis> expression = axes.stream().filter(axis -> !axis.affectsIdentity()).toList();
        List<SettingsLayerElement.VerticalSlider> controls = new ArrayList<>(axes.size());
        addAxisSection(controls, "identity", identity);
        addAxisSection(controls, "expression", expression);
        if (!controls.isEmpty()) {
            form.add(verticalSliderGroup("axes", controls));
        }
    }

    private void addAxisSection(List<SettingsLayerElement.VerticalSlider> controls,
                                String key, List<Zonos3Controls.Axis> axes) {
        for (Zonos3Controls.Axis axis : axes) {
            controls.add(verticalSlider("axis." + axis.id(), label("advanced." + key), label("axis." + axis.id()),
                    () -> axis.normalized(values.getOrDefault(axis.id(), 0f)), axis.bipolar() ? -100 : 0, 100,
                    value -> setAxis(axis, value), axis.safeMinimumNormalized(), axis.safeMaximumNormalized(),
                    label("warning")));
        }
    }

    private UiText advancedStatus() {
        if (identityChanged()) {
            return basePreset.isEmpty() ? label("advanced.identity_changed.audio")
                    : label("advanced.identity_changed.preset");
        }
        return hasAdjustments() ? label("advanced.adjusted") : label("advanced.unchanged");
    }

    private void addSavePresetRows(List<SettingsLayerElement> form) {
        form.add(text("presetName", label("preset_name"), label("preset_name.hint"),
                () -> newPresetName, this::setNewPresetName));
        form.add(actions("presetSave",
                action("savePreset", label("action.save_preset"), this::canSavePreset, this::savePreset),
                action("reset", label("action.reset"), alwaysEnabled(), this::resetAdjustments)));
    }

    private void resetAdjustments() {
        if (closed || presetBusy) return;
        preview.stop();
        values.clear();
        speed = 1.0;
        notice = null;
        rebuild(false);
    }

    private void setNewPresetName(String value) {
        if (closed || presetBusy) return;
        String next = value == null ? "" : value;
        if (Objects.equals(newPresetName, next)) return;
        newPresetName = next;
        notice = null;
    }

    private List<String> sampleOptions() {
        List<String> samples = new ArrayList<>();
        samples.add(NO_SAMPLE);
        library.voiceSamples().stream().filter(name -> name.toLowerCase(Locale.ROOT).endsWith(".wav")).forEach(samples::add);
        return List.copyOf(samples);
    }

    private void setAxis(Zonos3Controls.Axis axis, double percent) {
        if (closed || presetBusy) return;
        float value = axis.fromNormalized((float) percent);
        if (value == values.getOrDefault(axis.id(), 0f)) return;
        if (value == 0f) values.remove(axis.id());
        else values.put(axis.id(), value);
        preview.stop();
    }

    private boolean customAudio() {
        return CUSTOM.equals(preset) && basePreset.isEmpty();
    }

    private boolean hasAudio() {
        return !referenceSample.isBlank();
    }

    private String sample() {
        return customAudio() ? referenceSample : "";
    }

    private Zonos3Controls.Preset base() {
        return metadata == null || basePreset.isEmpty() ? null : metadata.controls().preset(basePreset);
    }

    private Map<String, Float> baseline() {
        Zonos3Controls.Preset base = base();
        return base == null ? Map.of() : base.values();
    }

    private boolean hasAdjustments() {
        Map<String, Float> baseValues = baseline();
        for (Zonos3Controls.Axis axis : metadata.controls().axes()) {
            float start = baseValues.getOrDefault(axis.id(), 0f);
            float current = values.getOrDefault(axis.id(), 0f);
            if (Math.abs(start - current) > 1e-4f) return true;
        }
        return false;
    }

    private boolean identityChanged() {
        Map<String, Float> baseValues = baseline();
        for (Zonos3Controls.Axis axis : metadata.controls().axes()) {
            if (!axis.affectsIdentity()) continue;
            float start = baseValues.getOrDefault(axis.id(), 0f);
            float current = values.getOrDefault(axis.id(), 0f);
            if (Math.abs(start - current) > 1e-4f) return true;
        }
        return false;
    }

    private void selectSample(String name) {
        if (closed || presetBusy || !customAudio()) return;
        if (name == null || !sampleOptions().contains(name)) return;
        referenceSample = NO_SAMPLE.equals(name) ? "" : name;
        inputChanged();
    }

    private void inputChanged() {
        long revision = ++inputRevision;
        preview.stop();
        inspection = null;
        notice = null;
        if (!hasAudio()) return;
        Path path = snapshot().samplePath(directory);
        if (path == null) {
            notice = tts("failure.zonos3_reference_invalid");
            return;
        }
        double max = metadata.maxSeconds();
        library.submitIoTask(() -> {
            try {
                var check = TtsReferenceAudioCheck.inspect(path, max, () -> revision != inputRevision);
                scheduler.execute(() -> {
                    if (revision == inputRevision) inspection = check;
                });
            } catch (CancellationException cancelled) {
                // The next selection or closing the window superseded this clip.
            }
        }, () -> scheduler.execute(() -> {
            if (revision == inputRevision) notice = label("busy");
        }));
    }

    private void setPreviewText(String value) {
        if (closed || presetBusy) return;
        String next = value == null ? "" : value;
        if (Objects.equals(previewText, next)) return;
        previewText = next;
        preview.stop();
    }

    private boolean canManagePresets() {
        return !closed && !presetBusy && !importer.busy();
    }

    private boolean canAcquire() {
        return !closed && !presetBusy && !importer.busy();
    }

    private void openLibrary() {
        if (closed || presetBusy) return;
        library.openVoiceLibraryFolderAsync();
    }

    private void importSample() {
        if (!canAcquire() || !customAudio()) return;
        preview.stop();
        notice = null;
        importRevision = inputRevision;
        importer.start(tts("dialog.voice_import"));
    }

    private void imported(String name) {
        if (closed || !customAudio() || importRevision != inputRevision) return;
        if (name == null || name.isBlank()) notice = tts("message.voice_import_failed");
        else selectSample(name);
    }

    private boolean canSavePreset() {
        return !closed && !presetBusy && !importer.busy() && CUSTOM.equals(preset) && voiceAvailable();
    }

    private void savePreset() {
        if (!canSavePreset()) return;
        String name = newPresetName.trim();
        if (name.isEmpty()) {
            notice = label("preset_name.empty");
            return;
        }
        if (name.length() > Zonos3VoicePresetStore.MAX_NAME_LENGTH) {
            notice = label("preset_name.too_long", Zonos3VoicePresetStore.MAX_NAME_LENGTH);
            return;
        }
        if (Zonos3VoicePresetStore.nameTaken(name, userPresets)) {
            notice = label("preset_name.duplicate");
            return;
        }
        presetBusy = true;
        notice = null;
        rebuild(false);
        String base = basePreset;
        String voice = voiceId;
        String sample = referenceSample;
        Map<String, Float> snapshot = Map.copyOf(values);
        library.submitIoTask(() -> {
            try {
                List<Zonos3VoicePresetStore.Preset> updated = presetStore.add(name, base, voice, sample, snapshot);
                scheduler.execute(() -> savedPreset(updated, name));
            } catch (IOException | IllegalArgumentException failure) {
                scheduler.execute(this::presetSaveFailed);
            }
        }, () -> scheduler.execute(this::presetSaveFailed));
    }

    private void savedPreset(List<Zonos3VoicePresetStore.Preset> updated, String name) {
        if (closed) return;
        presetBusy = false;
        userPresets = List.copyOf(updated);
        Zonos3VoicePresetStore.Preset saved = updated.stream()
                .filter(candidate -> candidate.name().equalsIgnoreCase(name)).findFirst().orElse(null);
        if (saved != null) {
            adoptUserPreset(saved);
            rebuild(false);
            notice = label("preset.saved", saved.name());
        } else {
            rebuild(false);
            notice = label("preset.save_failed");
        }
    }

    private void presetSaveFailed() {
        if (closed) return;
        presetBusy = false;
        notice = label("preset.save_failed");
        rebuild(false);
    }

    private void requestDeletePreset(String id) {
        if (!canManagePresets()) return;
        if (!id.equals(deleteConfirmation)) {
            deleteConfirmation = id;
            rebuild(false);
            return;
        }
        deleteConfirmation = "";
        Zonos3VoicePresetStore.Preset removed = userPreset(id);
        presetBusy = true;
        notice = null;
        rebuild(false);
        library.submitIoTask(() -> {
            try {
                List<Zonos3VoicePresetStore.Preset> updated = presetStore.delete(id);
                scheduler.execute(() -> deletedPreset(updated, removed));
            } catch (IOException failure) {
                scheduler.execute(this::presetDeleteFailed);
            }
        }, () -> scheduler.execute(this::presetDeleteFailed));
    }

    private void deletedPreset(List<Zonos3VoicePresetStore.Preset> updated, Zonos3VoicePresetStore.Preset removed) {
        if (closed) return;
        presetBusy = false;
        userPresets = List.copyOf(updated);
        if (removed != null && Zonos3VoiceSettings.userPreset(removed.id()).equals(preset)) {
            preset = CUSTOM;
            presetName = "";
            basePreset = removed.basePreset();
            voiceId = knownVoice(removed.voiceId());
            referenceSample = removed.referenceSample();
            values.clear();
            values.putAll(removed.controls());
            sanitizeValues();
            advanced = false;
            newPresetName = "";
            rebuild();
            notice = label("preset.deleted");
        } else {
            rebuild(false);
            notice = label("preset.deleted");
        }
    }

    private void presetDeleteFailed() {
        if (closed) return;
        presetBusy = false;
        notice = label("preset.delete_failed");
        rebuild(false);
    }

    private Zonos3VoicePresetStore.Preset userPreset(String id) {
        return userPresets.stream().filter(saved -> saved.id().equalsIgnoreCase(id)).findFirst().orElse(null);
    }

    /** The built-in voice as the model spells it, so the panel compares names the same way the model does. */
    private String knownVoice(String name) {
        return knownVoice(name, "");
    }

    private String knownVoice(String name, String fallback) {
        if (name == null || name.isBlank()) return fallback;
        if (metadata == null) return fallback;
        return metadata.voices().stream().filter(name::equalsIgnoreCase).findFirst().orElse(fallback);
    }

    String previewText() {
        return previewText;
    }

    private UiText quality(TtsReferenceAudioCheck.Inspection check) {
        return label("duration", String.format(Locale.ROOT, "%.1f", check.durationSeconds()),
                Math.round(metadata.maxSeconds()), label("quality." + check.quality().name().toLowerCase(Locale.ROOT)));
    }

    private UiText statusText() {
        if (notice != null) return notice;
        if (presetBusy) return label("preset.working");
        if (importer.busy()) return label("importing");
        if (metadata != null) {
            if (hasAudio()) {
                if (inspection == null) return label("checking");
                if (!inspection.usable()) return quality(inspection);
            } else if (CUSTOM.equals(preset) && basePreset.isEmpty()) {
                return tts("failure.zonos3_mode_incomplete");
            } else if (!metadata.voices().contains(voiceId)) {
                return tts("failure.zonos3_voice_unknown");
            }
        }
        return previewText.isBlank() ? tts("validation.preview_empty") : preview.status();
    }

    private boolean voiceAvailable() {
        if (metadata == null) return false;
        if (hasAudio()) return inspection != null && inspection.usable();
        return metadata.voices().contains(voiceId);
    }

    private boolean ready() {
        if (metadata == null || !canAcquire() || previewText.isBlank()) return false;
        return voiceAvailable();
    }

    private boolean canPreview() {
        return ready() && preview.canStart();
    }

    private void startPreview() {
        if (!canPreview()) return;
        notice = null;
        preview.model(model, previewText, snapshot().profile(directory, (float) speed, speakerId));
    }

    private Zonos3VoiceSettings snapshot() {
        return new Zonos3VoiceSettings(preset, presetName, basePreset, voiceId, referenceSample, values);
    }

    static UiText summary(Zonos3VoiceSettings voice) {
        if (voice == null) return UiText.literal("");
        if (voice.isCustom()) {
            if (!voice.referenceSample().isBlank()) {
                return label(voice.controls().isEmpty() ? "summary.clone" : "summary.custom",
                        voice.referenceSample());
            }
            if (!voice.voiceId().isBlank()) {
                return label("summary.custom", voice.voiceId());
            }
            if (!voice.basePreset().isBlank()) {
                return label("summary.custom", label("preset." + voice.basePreset()));
            }
            return label("preset.custom");
        }
        String userId = Zonos3VoiceSettings.userId(voice.preset());
        if (!userId.isEmpty()) {
            return label("summary.mine", voice.presetName().isBlank() ? userId : voice.presetName());
        }
        return label("preset." + voice.preset());
    }

    static UiText label(String key, Object... args) {
        return tts("zonos3." + key, args);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        ++inputRevision;
        importer.close();
        preview.stop();
    }
}
