package com.rheinmetal.tianshu.echo.settings;

import com.rheinmetal.tianshu.client.api.settings.SettingsButtonStyle;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElement;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElement.Select;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerModel;
import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.host.ClientFilePicker;
import com.rheinmetal.tianshu.client.host.ClientScheduler;
import com.rheinmetal.tianshu.echo.TtsVoiceLibraryService;
import com.rheinmetal.tianshu.echo.model.Zonos3VoiceSettings;
import com.rheinmetal.tianshu.echo.model.Zonos3VoiceSettings.BaseSource;
import com.rheinmetal.tianshu.echo.runtime.ZonosVoiceMode;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3Config;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3Controls;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3ModelFiles;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3Voices;
import com.rheinmetal.tianshu.echo.voice.TtsReferenceAudioCheck;
import com.rheinmetal.tianshu.echo.voice.TtsVoiceRecorder;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;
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

    private static final List<String> MODES = Arrays.stream(ZonosVoiceMode.values()).map(Enum::name).toList();
    private static final List<String> SOURCES = Arrays.stream(BaseSource.values()).map(Enum::name).toList();
    private static final String DEFAULT = "default";
    private static final String MODIFIED = "modified";
    private static final String NO_SAMPLE = "__none__";

    private final ClientScheduler scheduler;
    private final TtsVoiceLibraryService library;
    private final Path directory;
    private final TtsVoiceRecorder.TaskExecutor io;
    private final TtsVoiceRecorder recorder;
    private final TtsVoiceImportController importer;
    private final TtsPreviewController preview;
    private final String model;
    private final int speakerId;
    private final Map<String, Float> values;
    private ZonosVoiceMode mode;
    private BaseSource source;
    private String voiceId;
    private String baseSample;
    private String referenceSample;
    private String preset;
    private String previewText;
    private double speed;

    private Metadata metadata;
    private List<SettingsLayerElement> rows = List.of(status("loading", () -> label("loading")));
    private TtsReferenceAudioCheck.Inspection inspection;
    private UiText notice;
    private volatile long inputRevision;
    private boolean recording;
    private long importRevision;
    private boolean closed;

    Zonos3VoicePanel(String model, Plan initial, String previewText, TtsPreviewController preview,
                     TtsVoiceLibraryService library, Path directory, ClientScheduler scheduler, ClientFilePicker picker) {
        this.model = model;
        this.preview = preview;
        this.library = library;
        this.directory = directory;
        this.scheduler = scheduler;
        this.io = library.audioTaskExecutor(false);
        this.recorder = new TtsVoiceRecorder(library.audioTaskExecutor(true));
        this.importer = new TtsVoiceImportController(picker, scheduler, library::importVoiceSampleAsync,
                this::imported, () -> {});
        this.previewText = previewText;
        speed = initial.speed();
        speakerId = initial.speakerId();
        Zonos3VoiceSettings voice = initial.voice();
        mode = voice.mode();
        source = voice.baseSource();
        voiceId = voice.voiceId();
        baseSample = voice.baseSample();
        referenceSample = voice.referenceSample();
        preset = voice.preset();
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
        try {
            io.execute(() -> {
                try {
                    Metadata loaded = Metadata.load(modelDirectory);
                    scheduler.execute(() -> initialize(loaded));
                } catch (IOException | RuntimeException failure) {
                    scheduler.execute(this::loadFailed);
                }
            }, ignored -> scheduler.execute(this::loadFailed));
        } catch (RejectedExecutionException busy) {
            loadFailed();
        }
    }

    private void loadFailed() {
        if (!closed) rows = List.of(status("error", () -> tts("failure.zonos3_model_incomplete")));
    }

    void initialize(Metadata loaded) {
        if (closed) return;
        metadata = loaded;
        voiceId = loaded.voices().stream().filter(voiceId::equalsIgnoreCase).findFirst().orElse(voiceId);
        values.entrySet().removeIf(entry -> {
            var axis = loaded.controls().axis(entry.getKey());
            return axis == null || !axis.inRange(entry.getValue());
        });
        rebuild();
    }

    private void rebuild() {
        List<SettingsLayerElement> form = new ArrayList<>();
        form.add(new Select("mode", label("mode"), () -> mode.name(), () -> MODES, id -> {
            mode = ZonosVoiceMode.valueOf(id);
            rebuild();
        }, id -> label("mode." + id.toLowerCase(Locale.ROOT))));
        if (mode == ZonosVoiceMode.TEXT_ONLY) {
            form.add(new Select("source", label("source"), () -> source.name(), () -> SOURCES, id -> {
                source = BaseSource.valueOf(id);
                rebuild();
            }, id -> label("source." + id.toLowerCase(Locale.ROOT))));
        }
        if (usesBuiltIn()) {
            form.add(select("builtIn", label("built_in"), () -> voiceId, metadata::voices, id -> {
                voiceId = id;
                rebuild();
            }));
            if (!metadata.voices().contains(voiceId)) {
                form.add(status("voiceCheck", () -> tts("failure.zonos3_voice_unknown")));
            }
        } else {
            addSampleRows(form);
        }
        if (mode == ZonosVoiceMode.AUDIO_ONLY) {
            form.add(slider("speed", tts("option.speed"), () -> speed, 0.5, 2.0, value -> {
                speed = value;
                preview.stop();
            }));
        }
        if (mode.usesControls()) {
            addControlRows(form);
        }
        rows = List.copyOf(form);
        inputChanged();
    }

    private void addSampleRows(List<SettingsLayerElement> form) {
        form.add(new Select("sample", label(mode.requiresReference() ? "reference" : "source.library_sample"),
                () -> sample().isBlank() ? NO_SAMPLE : sample(), this::sampleOptions,
                this::selectSample, name -> NO_SAMPLE.equals(name) ? UiText.key("tianshu.gui.common.not_selected") : UiText.literal(name)));
        form.add(actions("audio",
                action("import", tts("action.voice_import"), this::canAcquire, this::importSample),
                action("record", label("record"), this::canAcquire, this::record),
                action("end", label("end"), () -> recording, recorder::stop)));
        form.add(status("quality", this::quality));
        form.add(status("advice", () -> label("advice")));
    }

    private void addControlRows(List<SettingsLayerElement> form) {
        if (mode == ZonosVoiceMode.AUDIO_TEXT) {
            form.add(status("locked", () -> label("locked")));
        }
        List<Zonos3Controls.Preset> choices = metadata.controls().presets(mode);
        List<String> options = new ArrayList<>();
        options.add(DEFAULT);
        choices.forEach(choice -> options.add(choice.id()));
        List<Zonos3Controls.Axis> axes = metadata.controls().axes(mode);
        preset = matchingPreset(choices);
        form.add(new Select("preset", label("preset"), () -> preset, () -> options, id -> {
            if (!options.contains(id)) return;
            preview.stop();
            axes.forEach(axis -> values.remove(axis.id()));
            choices.stream().filter(choice -> choice.id().equals(id)).findFirst()
                    .ifPresent(choice -> values.putAll(choice.values()));
            preset = id;
        }, id -> label("preset." + id)));
        String group = "";
        for (var axis : axes) {
            if (!group.equals(axis.group())) {
                group = axis.group();
                form.add(status("group." + group, () -> label("group." + axis.group())));
            }
            form.add(slider("axis." + axis.id(), label("axis." + axis.id()),
                    () -> axis.normalized(values.getOrDefault(axis.id(), 0f)), axis.bipolar() ? -100 : 0, 100,
                    value -> setAxis(axis, value), axis.safeMinimumNormalized(), axis.safeMaximumNormalized(),
                    label("warning")));
        }
    }

    private List<String> sampleOptions() {
        List<String> samples = new ArrayList<>();
        samples.add(NO_SAMPLE);
        library.voiceSamples().stream().filter(name -> name.toLowerCase(Locale.ROOT).endsWith(".wav")).forEach(samples::add);
        return List.copyOf(samples);
    }

    /** A mode change can hide part of a preset, or reveal other edits behind a delivery-only preset. */
    private String matchingPreset(List<Zonos3Controls.Preset> choices) {
        Map<String, Float> active = metadata.controls().effective(mode, values);
        if (active.isEmpty()) return DEFAULT;
        return choices.stream().filter(choice -> choice.values().equals(active))
                .map(Zonos3Controls.Preset::id).findFirst().orElse(MODIFIED);
    }

    private void setAxis(Zonos3Controls.Axis axis, double percent) {
        float value = axis.fromNormalized((float) percent);
        if (value == values.getOrDefault(axis.id(), 0f)) return;
        if (value == 0f) values.remove(axis.id());
        else values.put(axis.id(), value);
        preset = MODIFIED;
        preview.stop();
    }

    private boolean usesBuiltIn() {
        return mode == ZonosVoiceMode.TEXT_ONLY && source == BaseSource.BUILT_IN;
    }

    private String sample() {
        return mode.requiresReference() ? referenceSample : baseSample;
    }

    private void selectSample(String name) {
        String selected = NO_SAMPLE.equals(name) ? "" : name;
        if (mode.requiresReference()) referenceSample = selected;
        else baseSample = selected;
        inputChanged();
    }

    private void inputChanged() {
        long revision = ++inputRevision;
        preview.stop();
        recorder.cancel();
        recording = false;
        inspection = null;
        notice = null;
        if (usesBuiltIn() || sample().isBlank()) return;
        Path path = snapshot().samplePath(directory);
        double max = metadata.maxSeconds();
        try {
            io.execute(() -> {
                try {
                    var check = TtsReferenceAudioCheck.inspect(path, max, () -> revision != inputRevision);
                    scheduler.execute(() -> {
                        if (revision == inputRevision) inspection = check;
                    });
                } catch (java.util.concurrent.CancellationException cancelled) {
                    // The next selection or closing the window superseded this clip.
                }
            }, ignored -> scheduler.execute(() -> {
                if (revision == inputRevision) notice = label("busy");
            }));
        } catch (RejectedExecutionException busy) {
            notice = label("busy");
        }
    }

    private void setPreviewText(String value) {
        String next = value == null ? "" : value;
        if (Objects.equals(previewText, next)) return;
        previewText = next;
        preview.stop();
    }

    private boolean canAcquire() {
        return !closed && !recording && !importer.busy();
    }

    private void importSample() {
        if (!canAcquire()) return;
        preview.stop();
        notice = null;
        importRevision = inputRevision;
        importer.start(tts("dialog.voice_import"));
    }

    private void imported(String name) {
        if (closed || usesBuiltIn() || importRevision != inputRevision) return;
        if (name == null || name.isBlank()) notice = tts("message.voice_import_failed");
        else selectSample(name);
    }

    private void record() {
        if (!canAcquire()) return;
        preview.stop();
        long revision = inputRevision;
        notice = null;
        recording = true;
        try {
            recorder.start(directory, metadata.maxSeconds()).whenComplete((result, failure) -> scheduler.execute(() -> {
                if (revision != inputRevision) return;
                recording = false;
                if (failure != null || result == null) {
                    notice = label("record_failed");
                } else if (result.successful()) {
                    library.refreshVoiceSamplesAsync(null);
                    selectSample(result.file().getFileName().toString());
                } else {
                    notice = result.inspection() == null ? label("record_failed") : quality(result.inspection());
                }
            }));
        } catch (RuntimeException unavailable) {
            recording = false;
            notice = label("record_failed");
        }
    }

    String previewText() {
        return previewText;
    }

    private UiText quality() {
        if (recording) return label("recording");
        if (importer.busy()) return label("importing");
        if (sample().isBlank()) return tts("failure.zonos3_mode_incomplete");
        return inspection == null ? label("checking") : quality(inspection);
    }

    private UiText quality(TtsReferenceAudioCheck.Inspection check) {
        return label("duration", String.format(Locale.ROOT, "%.1f", check.durationSeconds()),
                Math.round(metadata.maxSeconds()), label("quality." + check.quality().name().toLowerCase(Locale.ROOT)));
    }

    private UiText statusText() {
        if (notice != null) return notice;
        return previewText.isBlank() ? tts("validation.preview_empty") : preview.status();
    }

    private boolean ready() {
        if (metadata == null || !canAcquire() || previewText.isBlank()) return false;
        return usesBuiltIn() ? metadata.voices().contains(voiceId) : inspection != null && inspection.usable();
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
        String selection = mode.usesControls() && !DEFAULT.equals(preset) ? preset : "";
        return new Zonos3VoiceSettings(mode, source, voiceId, baseSample, referenceSample, selection, values);
    }

    static UiText summary(Zonos3VoiceSettings voice) {
        UiText modeLabel = label("mode." + voice.mode().name().toLowerCase(Locale.ROOT));
        if (!voice.mode().usesControls()) return modeLabel;
        String name = voice.preset().isBlank() ? DEFAULT : voice.preset();
        return label("summary", modeLabel, label("preset." + name));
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
        recorder.close();
        preview.stop();
    }
}
