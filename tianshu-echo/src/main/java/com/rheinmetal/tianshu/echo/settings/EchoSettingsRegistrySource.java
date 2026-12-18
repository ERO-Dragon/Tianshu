package com.rheinmetal.tianshu.echo.settings;

import com.rheinmetal.tianshu.echo.TtsModuleId;

import com.rheinmetal.tianshu.client.api.settings.ModuleSettingsContext;
import com.rheinmetal.tianshu.client.api.settings.ModuleSettingsPanel;
import com.rheinmetal.tianshu.client.api.settings.SettingsButtonStyle;
import com.rheinmetal.tianshu.client.api.settings.SettingsListCard;
import com.rheinmetal.tianshu.client.settings.model.ModuleSettingsCategory;
import com.rheinmetal.tianshu.client.settings.registry.TianshuSettingsRegistry;
import com.rheinmetal.tianshu.client.settings.registry.TianshuSettingsRegistrySource;
import com.rheinmetal.tianshu.client.host.ClientFilePicker;
import com.rheinmetal.tianshu.client.host.ClientScheduler;
import com.rheinmetal.tianshu.client.host.ClientTextProvider;
import com.rheinmetal.tianshu.client.host.ClientUiHost;
import com.rheinmetal.tianshu.client.settings.session.MutableSettingsValue;
import com.rheinmetal.tianshu.client.settings.session.SettingsSaveResult;
import com.rheinmetal.tianshu.client.settings.session.SettingsSaveTransaction;
import com.rheinmetal.tianshu.client.settings.session.SettingsValidationResult;
import com.rheinmetal.tianshu.api.assembly.ModuleRuntimeServices;
import com.rheinmetal.tianshu.core.runtime.RuntimeRefreshReason;
import com.rheinmetal.tianshu.echo.TtsModelService;
import com.rheinmetal.tianshu.echo.TtsModuleService;
import com.rheinmetal.tianshu.echo.TtsVoiceLibraryService;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerHost;
import com.rheinmetal.tianshu.echo.model.Zonos3VoiceSettings;
import com.rheinmetal.tianshu.echo.runtime.TtsVoiceProfile;
import com.rheinmetal.tianshu.echo.model.TtsModelSettings;
import com.rheinmetal.tianshu.model.lifecycle.ModelDownloadCallback;
import com.rheinmetal.tianshu.model.ModelAvailabilitySnapshot;
import com.rheinmetal.tianshu.echo.model.TtsModelInfo;
import com.rheinmetal.tianshu.echo.synthesis.cloud.TtsCloudProviders;
import com.rheinmetal.tianshu.echo.synthesis.cloud.TtsCloudSettings;
import com.rheinmetal.tianshu.model.ModelDownloadProgress;
import com.rheinmetal.tianshu.model.ModelDownloadStage;

import com.rheinmetal.tianshu.client.api.text.UiText;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.LinkedHashMap;
import java.util.Map;

public final class EchoSettingsRegistrySource implements TianshuSettingsRegistrySource {
    private static final String MODULE_ID = TtsModuleId.VALUE;
    private static final long DOWNLOAD_REFRESH_INTERVAL_MILLIS = 250L;
    private static final UiText TITLE = tts("title");
    private static final UiText DESCRIPTION = tts("description");

    static UiText tts(String key, Object... args) {
        return UiText.key("tianshu.gui.tts." + key, args);
    }

    private static UiText common(String key, Object... args) {
        return UiText.key("tianshu.gui.common." + key, args);
    }

    private final ModuleRuntimeServices services;
    private final EchoSettingsAccess config;
    private final ClientScheduler scheduler;
    private final ClientUiHost uiHost;
    private final ClientFilePicker filePicker;
    private final SettingsLayerHost layers;
    private final ClientTextProvider textProvider;

    public EchoSettingsRegistrySource(ModuleRuntimeServices services, EchoSettingsAccess config,
                                     ClientScheduler scheduler, ClientUiHost uiHost,
                                     ClientFilePicker filePicker, ClientTextProvider textProvider) {
        this(services, config, scheduler, uiHost, filePicker, textProvider, null);
    }

    public EchoSettingsRegistrySource(ModuleRuntimeServices services, EchoSettingsAccess config,
                                     ClientScheduler scheduler, ClientUiHost uiHost,
                                     ClientFilePicker filePicker, ClientTextProvider textProvider, SettingsLayerHost layers) {
        this.services = services;
        this.config = config;
        this.scheduler = scheduler;
        this.uiHost = uiHost;
        this.filePicker = filePicker;
        this.layers = layers;
        this.textProvider = textProvider;
    }

    @Override
    public void contribute(TianshuSettingsRegistry registry, ModuleSettingsContext context) {
        if (registry == null || context == null || services == null || config == null) {
            return;
        }
        TtsSettingsDraft draft = new TtsSettingsDraft(config, services, context, scheduler, uiHost, filePicker, textProvider, layers);
        context.settingsSessions().registerOrReplace(draft);
        registry.registerCategory(ModuleSettingsCategory.builder(MODULE_ID)
                .title(TITLE)
                .description(DESCRIPTION)
                .order(30)
                .panel((panel, panelContext) -> buildPanel(panel, panelContext, draft))
                .build());
    }

    private void buildPanel(ModuleSettingsPanel panel, ModuleSettingsContext context, TtsSettingsDraft draft) {
        // Two values, so the renderer rebuilds the page on change and the rest of the panel follows the mode.
        panel.enable("tts.enabled", tts("enabled"), draft.enabled)
                .options("tts.backend", tts("section.backend"), draft::buildBackendModeOptions);
        if (draft.isCloudMode()) {
            panel.columns("tts.cloud.layout", List.of(1.0D), columns -> columns
                    .column(0, column -> buildCloudColumn(column, context, draft)));
            return;
        }
        if (!draft.runtimePage) {
            buildSettingsColumn(panel, context, draft);
            return;
        }
        panel.columns("tts.layout", 0.42D, 0.58D, columns -> columns
                .column(0, left -> buildSettingsColumn(left, context, draft))
                .column(1, right -> buildDownloadColumn(right, draft)));
    }

    /** The cloud panel is the whole page in cloud mode: the local model sections would not describe it. */
    private void buildCloudColumn(ModuleSettingsPanel panel, ModuleSettingsContext context, TtsSettingsDraft draft) {
        panel.options("tts.cloud", tts("section.cloud"), draft::buildCloudOptions);
        if (!draft.runtimePage) {
            return;
        }
        buildPreview(panel, draft);
        panel.status("tts.cloud.status", tts("section.cloud_status"), status -> status
                .row("tts.cloud.provider", tts("row.cloud_provider"), draft::cloudProviderStatus)
                .row("tts.cloud.voice", tts("row.cloud_voice"), draft::cloudVoiceStatus));
    }

    private void buildPreview(ModuleSettingsPanel panel, TtsSettingsDraft draft) {
        panel.compound("tts.preview", tts("section.preview"), draft::buildPreviewText,
                actions -> actions.button("tts.preview.start", tts("action.preview_start"), draft::startPreview, draft::canPreview)
                        .button("tts.preview.stop", tts("action.preview_stop"), draft.preview::stop, draft.preview::running),
                status -> status.row("tts.preview.status", tts("row.preview_status"), draft.preview::status));
    }

    private void buildSettingsColumn(ModuleSettingsPanel panel, ModuleSettingsContext context, TtsSettingsDraft draft) {
        if (!draft.runtimePage) {
            panel.options("tts.main", tts("section.main"), draft::buildMainOptions);
            return;
        }
        panel.compound("tts.main", tts("section.main"), draft::buildMainOptions,
                actions -> {},
                status -> status.row("tts.download.status", tts("row.download_status"), draft::downloadStatus));
        buildPreview(panel, draft);
        if (draft.zonosPlan != null) {
            panel.compound("tts.voice.actions", tts("section.voice_actions"), options -> {},
                    actions -> actions.button("tts.voice.panel", Zonos3VoicePanel.label("open"),
                                    draft::openVoicePanel, draft::canOpenVoicePanel)
                            .button("tts.voice.folder", tts("action.voice_folder"), draft::openVoiceLibraryFolder,
                                    draft.enabled::get),
                    status -> status.row("tts.voice.plan", Zonos3VoicePanel.label("plan"),
                                    () -> Zonos3VoicePanel.summary(draft.zonosPlan.voice()))
                            .row("tts.voice.selected", tts("row.voice_selected"), draft::selectedVoiceStatus));
            return;
        }
        panel.compound("tts.voice.actions", tts("section.voice_actions"), draft.enabled::get, draft::supportsVoiceClone,
                options -> options.select("tts.voice.sample", tts("option.voice_sample"), draft.voiceSampleOptions(),
                        draft.selectedVoiceSample, draft::voiceSampleOptionLabel),
                actions -> actions.button("tts.voice.import", tts("action.voice_import"), draft::importVoiceSample,
                                () -> !draft.voiceImportRunning())
                        .button("tts.voice.folder", tts("action.voice_folder"), draft::openVoiceLibraryFolder,
                                draft.enabled::get),
                status -> status.row("tts.voice.selected", tts("row.voice_selected"), draft::selectedVoiceStatus));
    }

    private void buildDownloadColumn(ModuleSettingsPanel panel, TtsSettingsDraft draft) {
        panel.<TtsModelInfo>catalog("tts.download.catalog", tts("section.download_models"), controls -> { }, list -> list
                        .items(draft::models)
                        .card(draft::downloadModelCard)
                        .itemActions((model, actions) -> draft.buildDownloadItemActions(actions))
                        .emptyText(tts("download.empty")));
    }

    private static final class TtsSettingsDraft implements com.rheinmetal.tianshu.client.settings.session.ModuleSettingsSession {
        private static final String NO_VOICE_SAMPLE = "__none__";

        private final EchoSettingsAccess config;
        private final ModuleRuntimeServices services;
        private final ModuleSettingsContext context;
        private final ClientScheduler scheduler;
        private final ClientUiHost uiHost;
        private final TtsVoiceImportController voiceImport;
        private final ClientTextProvider textProvider;
        private final MutableSettingsValue<Boolean> enabled;
        private final MutableSettingsValue<String> selectedModelName;
        private final MutableSettingsValue<String> previewText;
        private final MutableSettingsValue<Double> speed;
        private final MutableSettingsValue<String> selectedVoiceSample;
        private final MutableSettingsValue<String> backendMode;
        private final MutableSettingsValue<String> cloudProvider;
        private final MutableSettingsValue<String> cloudVoice;
        private final List<MutableSettingsValue<?>> savedValues;
        private final boolean runtimePage;
        private final List<TtsModelInfo> catalog;
        private final TtsPreviewController preview;
        private final ClientFilePicker filePicker;
        private final SettingsLayerHost layers;
        private final Map<TtsModelInfo, Zonos3VoicePanel.Plan> pendingPlans = new LinkedHashMap<>();
        private Zonos3VoicePanel.Plan zonosPlan;
        private Zonos3VoicePanel panel;
        private final AtomicBoolean downloadRefreshQueued = new AtomicBoolean(false);
        private volatile List<String> voiceSamples;
        private volatile long lastDownloadRefreshMillis;

        private TtsSettingsDraft(EchoSettingsAccess config, ModuleRuntimeServices services, ModuleSettingsContext context,
                                 ClientScheduler scheduler, ClientUiHost uiHost,
                                 ClientFilePicker filePicker, ClientTextProvider textProvider, SettingsLayerHost layers) {
            this.config = config;
            this.services = services;
            this.context = context;
            this.scheduler = scheduler;
            this.uiHost = uiHost;
            this.layers = layers;
            this.filePicker = filePicker;
            this.voiceImport = new TtsVoiceImportController(filePicker, scheduler,
                    (path, callback) -> voiceLibraryService().importVoiceSampleAsync(path, callback),
                    this::completeVoiceImport, this::refreshSettingsScreen);
            this.textProvider = textProvider;
            TtsModelService modelService = services.findService(TtsModelService.class).orElse(null);
            TtsVoiceLibraryService library = services.findService(TtsVoiceLibraryService.class).orElse(null);
            this.runtimePage = modelService != null && library != null && services.findService(TtsModuleService.class).isPresent();
            this.preview = runtimePage ? new TtsPreviewController(ttsModuleService(), scheduler,
                    this::refreshSettingsScreen, message -> context.showStatus(message, 4000)) : null;
            this.voiceSamples = List.of();
            this.catalog = (!runtimePage ? TtsModelInfo.loadCatalog() : modelService.catalog()).stream()
                    .filter(Objects::nonNull)
                    .filter(info -> info.name != null && !info.name.isBlank())
                    .sorted(Comparator.comparing(info -> info.name, String.CASE_INSENSITIVE_ORDER))
                    .toList();
            this.enabled = new MutableSettingsValue<>(config::isTtsEnabled, config::setTtsEnabled);
            this.selectedModelName = new MutableSettingsValue<>(this::currentModelName, ignored -> {}, Objects::nonNull);
            TtsModelInfo selected = resolveModel(selectedModelName.get());
            TtsModelSettings settings = runtimePage && selected != null ? modelSettings(selected) : new TtsModelSettings();
            this.zonosPlan = planFor(selected, settings);
            this.backendMode = new MutableSettingsValue<>(config::getTtsBackendMode, config::setTtsBackendMode, value -> value != null && !value.isBlank());
            this.previewText = new MutableSettingsValue<>(this::initialPreviewText, config::setTtsPreviewText, value -> value != null && !value.isBlank());
            this.speed = new MutableSettingsValue<>(() -> settings.speed, ignored -> {}, value -> value != null && value >= 0.1D && value <= 5.0D);
            this.selectedVoiceSample = new MutableSettingsValue<>(() -> normalizeVoiceSample(settings.selectedVoiceSample), ignored -> {});
            this.cloudProvider = new MutableSettingsValue<>(config::getCloudProviderId, config::setCloudProviderId, Objects::nonNull);
            this.cloudVoice = new MutableSettingsValue<>(config::getCloudVoice, config::setCloudVoice, Objects::nonNull);
            this.savedValues = List.of(enabled, selectedModelName, previewText, speed,
                    selectedVoiceSample, backendMode, cloudProvider, cloudVoice);
            if (runtimePage) {
                modelService.refreshModelAvailabilityAsync(() -> runOnClient(this::refreshSettingsScreen));
                voiceSamples = library.voiceSamples();
                library.refreshVoiceSamplesAsync(() -> runOnClient(() -> {
                    voiceSamples = library.voiceSamples();
                    refreshSettingsScreen();
                }));
            }
        }

        private void buildBackendModeOptions(com.rheinmetal.tianshu.client.api.settings.OptionTemplate options) {
            options.select("tts.backend.mode", tts("option.backend_mode"),
                    List.of(TtsCloudSettings.MODE_LOCAL, TtsCloudSettings.MODE_CLOUD),
                    backendMode::get, mode -> UiText.key("tianshu.gui.tts.backend." + mode.trim().toLowerCase(Locale.ROOT)),
                    mode -> changePreviewSelection(() -> backendMode.set(mode)), enabled::get);
        }

        private void buildCloudOptions(com.rheinmetal.tianshu.client.api.settings.OptionTemplate options) {
            options.select("tts.cloud.provider", tts("option.cloud_provider"),
                            TtsCloudProviders.providerIds(), cloudProvider, this::providerLabel, enabled::get)
                    .select("tts.cloud.voice", tts("option.cloud_voice"), cloudVoices(), cloudVoice,
                            this::voiceLabel, enabled::get);
        }

        private void buildMainOptions(com.rheinmetal.tianshu.client.api.settings.OptionTemplate options) {
            options.select("tts.model", tts("option.model"), modelNames(), selectedModelName::get, this::modelOptionLabel,
                    this::selectModel, enabled::get);
            if (runtimePage) {
                options.slider("tts.speed", tts("option.speed"), speed, 0.5D, 2.0D, enabled::get);
            } else {
                buildPreviewText(options);
            }
        }

        private void selectModel(String name) {
            if (Objects.equals(selectedModelName.get(), name)) {
                return;
            }
            TtsModelInfo previous = resolveModel(selectedModelName.get());
            if (previous != null && previous.isZonos3() && zonosPlan != null) {
                Zonos3VoicePanel.Plan current = currentPlan();
                TtsModelSettings stored = modelSettings(previous);
                Zonos3VoicePanel.Plan original = new Zonos3VoicePanel.Plan(
                        Zonos3VoiceSettings.from(previous, stored), stored.speed, stored.speakerId);
                if (current.equals(original)) pendingPlans.remove(previous);
                else pendingPlans.put(previous, current);
            }
            changePreviewSelection(() -> selectedModelName.set(name));
            if (runtimePage) {
                TtsModelInfo info = resolveModel(name);
                TtsModelSettings settings = info == null ? new TtsModelSettings() : modelSettings(info);
                zonosPlan = planFor(info, settings);
                speed.set(zonosPlan == null ? settings.speed : zonosPlan.speed());
                selectedVoiceSample.set(normalizeVoiceSample(settings.selectedVoiceSample));
            }
        }

        private void buildPreviewText(com.rheinmetal.tianshu.client.api.settings.OptionTemplate options) {
            options.text("tts.preview.text", tts("option.preview_text"), previewText, enabled::get);
        }

        @Override
        public String moduleId() {
            return MODULE_ID;
        }

        @Override
        public boolean dirty() {
            return !pendingPlans.isEmpty() || savedValues.stream().anyMatch(MutableSettingsValue::dirty);
        }

        @Override
        public SettingsValidationResult validate() {
            if (isCloudMode()) {
                // The local model is not what this mode runs: validating it would block a player who never
                // downloaded one from saving a perfectly usable cloud configuration.
                if (enabled.get() && !previewText.valid()) {
                    return SettingsValidationResult.failure(tts("validation.preview_empty"));
                }
                if (enabled.get() && cloudProviderEntry().filter(provider -> !provider.acceptsVoiceOverride(cloudVoice.get())).isPresent()) {
                    return SettingsValidationResult.failure(tts("validation.cloud_settings"));
                }
                return SettingsValidationResult.successful();
            }
            TtsModelInfo selected = resolveModel(selectedModelName.get());
            if (enabled.get() && selectedModelName.get() != null && !selectedModelName.get().isBlank() && (!selectedModelName.valid() || selected == null)) {
                return SettingsValidationResult.failure(tts("validation.invalid_model"));
            }
            ModelAvailabilitySnapshot availability = modelAvailability();
            if (enabled.get() && selected != null && availability.ready() && !isDownloaded(availability, selected)) {
                return SettingsValidationResult.failure(tts("validation.model_not_installed"));
            }
            if (enabled.get() && !previewText.valid()) {
                return SettingsValidationResult.failure(tts("validation.preview_empty"));
            }
            if (enabled.get() && !speed.valid()) {
                return SettingsValidationResult.failure(tts("validation.invalid_speed"));
            }
            return SettingsValidationResult.successful();
        }

        @Override
        public SettingsSaveResult save() {
            TtsSettingsSnapshot before = TtsSettingsSnapshot.from(config);
            var transaction = new SettingsSaveTransaction(savedValues.toArray(MutableSettingsValue<?>[]::new))
                    .write(config::getCustomTtsName, config::setCustomTtsName, selectedModelName.get());
            TtsModelInfo info = resolveModel(selectedModelName.get());
            if (runtimePage && info != null && !info.isZonos3()) {
                TtsModelSettings settings = modelSettings(info);
                settings.speed = speed.get();
                settings.selectedVoiceSample = NO_VOICE_SAMPLE.equals(selectedVoiceSample.get()) ? "" : selectedVoiceSample.get();
                writeSettings(transaction, info, settings);
            }
            Map<TtsModelInfo, Zonos3VoicePanel.Plan> plans = new LinkedHashMap<>(pendingPlans);
            if (zonosPlan != null) plans.put(info, currentPlan());
            plans.forEach((model, plan) -> {
                if (!modelService().hasModelDirectory(model)) return;
                TtsModelSettings settings = new TtsModelSettings();
                settings.speed = plan.speed();
                settings.speakerId = plan.speakerId();
                settings.zonos3 = plan.voice();
                writeSettings(transaction, model, settings);
            });
            transaction.commit(config::save);
            pendingPlans.clear();
            TtsSettingsSnapshot after = TtsSettingsSnapshot.from(config);
            if (runtimePage) {
                settingsApplier().apply(before, after);
            }
            // Applying a runtime change already asks the module host to refresh itself; nothing here waits for a
            // game restart or for the player to reload the runtime by hand.
            return SettingsSaveResult.success(tts("message.saved"), true, false, false);
        }

        private void writeSettings(SettingsSaveTransaction transaction, TtsModelInfo model, TtsModelSettings settings) {
            transaction.write(() -> modelSettings(model), value -> modelService().saveSettings(model, value), settings);
        }

        @Override
        public void reset() {
            closeVoicePanel();
            savedValues.forEach(MutableSettingsValue::reset);
            pendingPlans.clear();
            TtsModelInfo info = resolveModel(selectedModelName.get());
            zonosPlan = runtimePage && info != null ? planFor(info, modelSettings(info)) : null;
        }

        private Zonos3VoicePanel.Plan planFor(TtsModelInfo info, TtsModelSettings settings) {
            if (!runtimePage || info == null || !info.isZonos3()) return null;
            return pendingPlans.getOrDefault(info, new Zonos3VoicePanel.Plan(
                    Zonos3VoiceSettings.from(info, settings), settings.speed, settings.speakerId));
        }

        private Zonos3VoicePanel.Plan currentPlan() {
            return new Zonos3VoicePanel.Plan(zonosPlan.voice(), speed.get(), zonosPlan.speakerId());
        }

        private boolean canOpenVoicePanel() {
            return enabled.get() && layers != null && panel == null && zonosPlan != null;
        }

        private void openVoicePanel() {
            TtsModelInfo info = resolveModel(selectedModelName.get());
            if (panel != null || zonosPlan == null || !enabled.get() || layers == null) return;
            preview.stop();
            var listening = new TtsPreviewController(ttsModuleService(), scheduler, () -> {}, message -> {});
            var editor = new Zonos3VoicePanel(info.name, info.bundledVoiceSample, currentPlan(),
                    previewText.get(), listening, voiceLibraryService(), config.getVoiceLibraryPath(),
                    config.getTtsBasePath(), scheduler, filePicker);
            panel = editor;
            try {
                layers.open(editor.layer(plan -> {
                    if (panel != editor) return;
                    zonosPlan = plan;
                    previewText.set(editor.previewText());
                    TtsModelSettings stored = modelSettings(info);
                    Zonos3VoicePanel.Plan persisted = new Zonos3VoicePanel.Plan(
                            Zonos3VoiceSettings.from(info, stored), stored.speed, stored.speakerId);
                    if (plan.equals(persisted)) pendingPlans.remove(info);
                    else pendingPlans.put(info, plan);
                    speed.set(plan.speed());
                }, () -> {
                    if (panel != editor) return;
                    panel = null;
                    voiceSamples = voiceLibraryService().voiceSamples();
                    refreshSettingsScreen();
                }));
                editor.load(modelService().resolveModelDir(info));
            } catch (RuntimeException failure) {
                closeVoicePanel();
                throw failure;
            }
        }

        private void closeVoicePanel() {
            if (panel != null) {
                panel.close();
                panel = null;
            }
            if (preview != null) preview.stop();
        }

        private List<String> modelNames() {
            ModelAvailabilitySnapshot availability = modelAvailability();
            List<String> downloaded = catalog.stream()
                    .filter(model -> !runtimePage || isDownloaded(availability, model))
                    .map(info -> info.name)
                    .filter(name -> name != null && !name.isBlank())
                    .distinct()
                    .toList();
            List<String> values = new ArrayList<>(downloaded.size() + 2);
            values.add("");
            values.addAll(downloaded);
            return values;
        }

        private String currentModelName() {
            String configured = config.getCustomTtsName();
            return configured == null ? "" : configured;
        }

        private UiText modelOptionLabel(String modelName) {
            TtsModelInfo info = resolveModel(modelName);
            return info == null ? common("not_selected") : UiText.literal(info.getDisplayName());
        }

        private TtsModelInfo resolveModel(String name) {
            if (name == null || name.isBlank()) {
                return null;
            }
            for (TtsModelInfo info : catalog) {
                if (info.name != null && info.name.equalsIgnoreCase(name.trim())) {
                    return info;
                }
            }
            return null;
        }

        private TtsModelSettings modelSettings(TtsModelInfo info) {
            return modelService().loadSettings(info);
        }

        private boolean isCloudMode() {
            return TtsCloudSettings.MODE_CLOUD.equalsIgnoreCase(backendMode.get() == null ? "" : backendMode.get().trim());
        }

        private TtsCloudSettings cloudSettings() {
            return new TtsCloudSettings(cloudProvider.get(), config.getCloudEndpoint(), cloudVoice.get());
        }

        private java.util.Optional<TtsCloudProviders.Provider> cloudProviderEntry() {
            return cloudSettings().provider();
        }

        private List<String> cloudVoices() {
            return cloudProviderEntry()
                    .map(provider -> provider.voices().stream().map(TtsCloudProviders.Voice::id).toList())
                    .orElse(List.of());
        }

        private UiText providerLabel(String providerId) {
            return TtsCloudProviders.byId(providerId)
                    .map(provider -> UiText.key(provider.labelKey()))
                    .orElse(UiText.literal(providerId));
        }

        private UiText voiceLabel(String voiceId) {
            return cloudProviderEntry()
                    .flatMap(provider -> provider.voice(voiceId))
                    .map(voice -> UiText.key(voice.labelKey()))
                    .orElse(UiText.literal(voiceId));
        }

        private UiText cloudProviderStatus() {
            return cloudProviderEntry().map(provider -> UiText.key(provider.labelKey())).orElse(tts("status.idle"));
        }

        private UiText cloudVoiceStatus() {
            return cloudVoice.get().isBlank()
                    ? cloudProviderEntry().map(provider -> voiceLabel(provider.defaultVoice())).orElse(tts("status.idle"))
                    : voiceLabel(cloudVoice.get());
        }

        private boolean canPreview() {
            if (!enabled.get() || !preview.canStart() || !previewText.valid()) {
                return false;
            }
            if (isCloudMode()) {
                return cloudProviderEntry().filter(provider -> provider.acceptsVoiceOverride(cloudVoice.get())).isPresent();
            }
            TtsModelInfo model = resolveModel(selectedModelName.get());
            return model != null && isDownloaded(modelAvailability(), model);
        }

        private void startPreview() {
            if (!canPreview()) return;
            if (isCloudMode()) {
                preview.cloud(cloudSettings().toProfile(), previewText.get());
            } else {
                TtsModelInfo model = resolveModel(selectedModelName.get());
                preview.model(model.name, previewText.get(), voiceProfile(model));
            }
        }

        private TtsVoiceProfile voiceProfile(TtsModelInfo info) {
            if (zonosPlan != null) {
                return zonosPlan.voice().profile(config.getVoiceLibraryPath(), speed.get().floatValue(), zonosPlan.speakerId());
            }
            String selected = selectedVoiceSample.get();
            Path path = modelService().resolveVoiceSamplePath(info, NO_VOICE_SAMPLE.equals(selected) ? "" : selected);
            String sample = path == null ? "" : path.toString();
            return new TtsVoiceProfile("", speed.get().floatValue(), modelSettings(info).speakerId, sample);
        }

        private boolean supportsVoiceClone() {
            TtsModelInfo info = resolveModel(selectedModelName.get());
            return info != null && info.supportsVoiceClone();
        }

        private String initialPreviewText() {
            String configured = config.getTtsPreviewText();
            return configured == null || configured.isBlank()
                    ? defaultPreviewText()
                    : configured;
        }

        private String defaultPreviewText() {
            TtsModelInfo info = isCloudMode() ? null : resolveModel(selectedModelName.get());
            return textProvider.text(UiText.key(info == null ? TtsModelInfo.DEFAULT_PREVIEW_TEXT_KEY : info.getPreviewTextKey()));
        }

        private void changePreviewSelection(Runnable select) {
            closeVoicePanel();
            boolean usingDefault = Objects.equals(previewText.get(), defaultPreviewText());
            select.run();
            if (usingDefault) previewText.set(defaultPreviewText());
        }

        private List<String> voiceSampleOptions() {
            List<String> samples = new ArrayList<>();
            samples.add(NO_VOICE_SAMPLE);
            samples.addAll(voiceSamples);
            return samples.stream().distinct().toList();
        }

        private void importVoiceSample() {
            voiceImport.start(tts("dialog.voice_import"));
        }

        private void completeVoiceImport(String imported) {
            voiceSamples = voiceLibraryService().voiceSamples();
            if (imported == null || imported.isBlank()) {
                context.showStatus(tts("message.voice_import_failed"), 3000);
            } else {
                selectedVoiceSample.set(imported);
                context.showStatus(tts("message.voice_imported", imported), 3000);
            }
        }

        private boolean voiceImportRunning() {
            return voiceImport.busy();
        }

        @Override
        public void close() {
            closeVoicePanel();
            voiceImport.close();
        }

        private void openVoiceLibraryFolder() {
            voiceLibraryService().openVoiceLibraryFolderAsync();
        }

        private UiText localizedKey(String key, String fallbackSuffix) {
            if (key != null && key.startsWith("tianshu.gui.tts.")) {
                return UiText.key(key);
            }
            return tts(fallbackSuffix);
        }

        private UiText downloadStatus() {
            TtsModelService.DownloadStatus status = modelService().downloadStatus();
            if (status == null || status.progress() == null) {
                return tts("status.idle");
            }
            if (status.downloading() || status.paused() || status.cancelling()) {
                return progressLabel(status.progress());
            }
            // The row only ever described a download still running, so a finished one fell through to "idle" and the
            // outcome of pressing the button was invisible.
            ModelDownloadStage stage = status.progress().stage();
            if (stage == ModelDownloadStage.COMPLETED) {
                return tts("status.download_complete");
            }
            String detail = status.progress().detailCode();
            if (stage == ModelDownloadStage.CANCELLING) {
                if ("download.failed".equals(detail)) {
                    return tts("status.download_failed");
                }
                if ("download.cancelled".equals(detail)) {
                    return tts("status.cancelled");
                }
            }
            return tts("status.idle");
        }

        private void buildDownloadItemActions(com.rheinmetal.tianshu.client.api.settings.ItemActionTemplate<TtsModelInfo> actions) {
            actions.button("tts.download.item.start", tts("action.download"), SettingsButtonStyle.PRIMARY, this::startDownload, model -> cardState(model).canStartDownload())
                    .button("tts.download.item.pause", tts("action.pause"), this::pauseDownload, model -> cardState(model).canPauseDownload())
                    .button("tts.download.item.resume", tts("action.resume"), this::resumeDownload, model -> cardState(model).canResumeDownload())
                    .button("tts.download.item.cancel", tts("action.cancel"), SettingsButtonStyle.DANGER, this::cancelDownload, model -> cardState(model).canCancelDownload())
                    .button("tts.download.item.delete", tts("action.delete"), SettingsButtonStyle.DANGER, this::deleteModel, model -> cardState(model).canDeleteModel());
        }

        private void startDownload(TtsModelInfo info) {
            if (info == null || !cardState(info).canStartDownload()) {
                return;
            }
            if (modelService().hasModelContent(info)) {
                // The card was drawn from an availability snapshot that had not caught up with the disk yet. Starting
                // a download here creates a task that finishes in its own entry point, so the player presses a button
                // and watches nothing happen; report the model as ready and redraw the card instead.
                uiHost.showStatus(tts("message.download_complete"), 3000);
                refreshSettingsScreen();
                modelService().refreshModelAvailabilityAsync(() -> runOnClient(this::refreshSettingsScreen));
                return;
            }
            modelService().downloadModel(info, new ModelDownloadCallback() {
                @Override
                public void onProgress(ModelDownloadProgress progress) {
                    requestDownloadRefresh();
                }

                @Override
                public void onComplete() {
                    runOnClient(() -> {
                        uiHost.showStatus(tts("message.download_complete"), 3000);
                        refreshSettingsScreen();
                        services.requestRefresh(RuntimeRefreshReason.RESOURCE_CHANGED);
                    });
                }

                @Override
                public void onError(String message) {
                    runOnClient(() -> {
                        UiText downloadLabel = localizedKey(message, "status.download_failed");
                        uiHost.showStatus(downloadLabel, 4000);
                        refreshSettingsScreen();
                    });
                }

                @Override
                public void onCancelled() {
                    runOnClient(() -> {
                        uiHost.showStatus(tts("status.cancelled"), 1500);
                        refreshSettingsScreen();
                    });
                }
            });
        }

        private void pauseDownload(TtsModelInfo info) {
            if (!cardState(info).canPauseDownload()) {
                return;
            }
            modelService().pauseDownload();
            refreshSettingsScreen();
        }

        private void resumeDownload(TtsModelInfo info) {
            if (!cardState(info).canResumeDownload()) {
                return;
            }
            modelService().resumeDownload();
            refreshSettingsScreen();
        }

        private void cancelDownload(TtsModelInfo info) {
            if (!cardState(info).canCancelDownload()) {
                return;
            }
            modelService().cancelDownload();
            refreshSettingsScreen();
        }

        private boolean downloadInProgress() {
            TtsModelService.DownloadStatus status = modelService().downloadStatus();
            return status != null && status.downloading();
        }

        private UiText progressLabel(ModelDownloadProgress progress) {
            return switch (progress.stage()) {
                case CHECKING_NETWORK -> tts("status.download_preparing");
                case RESOLVING_FILES -> tts("status.download_resolving");
                case DOWNLOADING -> progress.downloadedBytes() > 0
                        ? tts("download.progress", sizeLabel(progress.downloadedBytes()), progress.percent())
                        : tts("status.downloading");
                case EXTRACTING -> tts("status.download_extracting");
                case MATERIALIZING -> tts("status.download_installing");
                case COMPLETED -> tts("status.download_complete");
                case PAUSED -> tts("status.paused");
                case CANCELLING -> tts("status.cancelling");
            };
        }

        private TtsModelCardState cardState(TtsModelInfo info) {
            TtsModelService.DownloadStatus status = modelService().downloadStatus();
            boolean downloading = status != null && status.downloading();
            boolean activeDownload = downloading && info != null && sameModel(info, resolveModel(status.activeModelName()));
            boolean paused = activeDownload && status.paused();
            boolean cancelling = activeDownload && status.cancelling();
            ModelAvailabilitySnapshot.Entry entry = info == null ? null : modelAvailability().entry(info.name);
            boolean known = entry != null;
            boolean installed = known && entry.installed();
            // A half-deleted or otherwise incomplete directory is not installed, but it still occupies the
            // model name; only "a directory exists" keeps its delete button usable.
            boolean hasDirectory = modelService().hasModelDirectory(info);
            boolean operationActive = downloading || modelService().isDeleting();
            return new TtsModelCardState(info, known, installed, hasDirectory, operationActive, activeDownload, paused, cancelling);
        }

        private void deleteModel(TtsModelInfo info) {
            if (info == null || downloadInProgress() || modelService().isDeleting()) {
                return;
            }
            String deletedModelName = info.name == null ? "" : info.name;
            UiText displayName = UiText.literal(info.getDisplayName());
            modelService().deleteModelAsync(info, deleted -> runOnClient(() -> {
                if (deleted) {
                    pendingPlans.remove(info);
                    if (!deletedModelName.isBlank() && deletedModelName.equalsIgnoreCase(selectedModelName.get())) {
                        selectModel("");
                    }
                    uiHost.showStatus(tts("message.deleted", displayName), 3000);
                } else {
                    uiHost.showStatus(tts("message.delete_failed"), 3000);
                }
                refreshSettingsScreen();
                if (deleted) {
                    services.requestRefresh(RuntimeRefreshReason.RESOURCE_CHANGED);
                }
            }));
        }

        // A download may finish after its original screen closes. Every draft reads the service's publication.
        private ModelAvailabilitySnapshot modelAvailability() {
            if (!runtimePage) {
                return ModelAvailabilitySnapshot.empty();
            }
            return services.findService(TtsModelService.class)
                    .map(TtsModelService::modelAvailability)
                    .orElseGet(ModelAvailabilitySnapshot::empty);
        }

        private static boolean isDownloaded(ModelAvailabilitySnapshot availability, TtsModelInfo info) {
            ModelAvailabilitySnapshot.Entry entry = availability.entry(info.name);
            return entry != null && entry.installed();
        }

        private boolean sameModel(TtsModelInfo left, TtsModelInfo right) {
            if (left == right) {
                return true;
            }
            if (left == null || right == null) {
                return false;
            }
            if (left.name != null && right.name != null) {
                return left.name.equalsIgnoreCase(right.name);
            }
            return Objects.equals(left.id, right.id);
        }

        /**
         * The download list, best recommendation first.
         *
         * <p>The page no longer carries filter or sort controls: a catalog of a few rows does not need a
         * query builder, and hiding models behind filters made "my model is missing" the default question.
         * The order is fixed so the list still reads as a recommendation instead of catalog file order.</p>
         */
        private List<TtsModelInfo> models() {
            return catalog.stream()
                    .sorted(Comparator.comparingInt(this::recommendedScore).reversed()
                            .thenComparing(Comparator.comparingInt(this::qualityScore).reversed())
                            .thenComparing(Comparator.comparingInt(this::performanceScore).reversed())
                            .thenComparing(TtsModelInfo::getDisplayName, String.CASE_INSENSITIVE_ORDER))
                    .toList();
        }

        private SettingsListCard downloadModelCard(TtsModelInfo info) {
            if (info == null) {
                return SettingsListCard.text(UiText.literal(""));
            }
            TtsModelCardState state = cardState(info);
            UiText title = UiText.literal(info.getDisplayName());
            UiText status = state.statusLabel();
            List<UiText> details = List.of(
                    tts("download.card.language", languageLabel(info)),
                    tts("download.card.size", sizeLabel(info.size)),
                    tts("download.card.voice_clone", common(info.supportsVoiceClone() ? "yes" : "no"))
            );
            List<UiText> badges = List.of(
                    scoreBadge(info.getPerformanceScore(), tts("badge.performance")),
                    scoreBadge(info.getSynthesisQualityScore(), tts("badge.quality")),
                    scoreBadge(info.getRecommendationScore(), tts("badge.recommendation"))
            );
            return new SettingsListCard(title, status, details, badges);
        }

        private UiText voiceSampleOptionLabel(String value) {
            return NO_VOICE_SAMPLE.equals(value) ? common("not_selected") : UiText.literal(value);
        }

        private String languageLabel(TtsModelInfo info) {
            if (info == null || info.lang == null || info.lang.isEmpty()) {
                return textProvider.text(common("unknown"));
            }
            return String.join(",", info.lang.stream()
                    .filter(value -> value != null && !value.isBlank())
                    .map(value -> value.toLowerCase(Locale.ROOT))
                    .toList());
        }

        private UiText scoreBadge(int score, UiText label) {
            return UiText.key("tianshu.gui.settings.badge.score", label, score);
        }

        /**
         * Formats a byte count with the units players see on download pages, where 1 MB is 1000 KB.
         *
         * <p>The catalog stores real byte totals, so the divisor has to agree with the label: dividing
         * by 1024 while printing "MB" made every model look smaller than the bytes it actually writes
         * to disk (a 426,581,541-byte model was shown as 406.8 MB).</p>
         */
        private String sizeLabel(long bytes) {
            if (bytes <= 0L) {
                return "-";
            }
            double value = bytes;
            String[] units = {"B", "KB", "MB", "GB"};
            int unit = 0;
            while (value >= 1000.0D && unit < units.length - 1) {
                value /= 1000.0D;
                unit++;
            }
            return unit == 0 ? String.format(Locale.ROOT, "%.0f %s", value, units[unit]) : String.format(Locale.ROOT, "%.1f %s", value, units[unit]);
        }

        private int qualityScore(TtsModelInfo info) {
            return info == null ? 0 : info.getSynthesisQualityScore();
        }

        private int recommendedScore(TtsModelInfo info) {
            return info == null ? 0 : info.getRecommendationScore();
        }

        private int performanceScore(TtsModelInfo info) {
            return info == null ? 0 : info.getPerformanceScore();
        }

        private UiText selectedVoiceStatus() {
            if (zonosPlan != null) {
                Zonos3VoiceSettings voice = zonosPlan.voice();
                if (!voice.activeSample().isBlank()) return UiText.literal(voice.activeSample());
                return voice.voiceId().isBlank()
                        ? common("not_selected")
                        : Zonos3VoicePanel.label("current", voice.voiceId());
            }
            if (!NO_VOICE_SAMPLE.equals(selectedVoiceSample.get())) {
                return UiText.literal(selectedVoiceSample.get());
            }
            TtsModelInfo info = resolveModel(selectedModelName.get());
            if (info != null && info.bundledVoiceSample != null) return tts("status.voice_model_default", info.bundledVoiceSample);
            Path defaultSample = modelService().resolveVoiceSamplePath(info, "");
            return defaultSample == null ? common("not_selected") : tts("status.voice_model_default", defaultSample.getFileName().toString());
        }

        private String normalizeVoiceSample(String value) {
            return value == null || value.isBlank() ? NO_VOICE_SAMPLE : value;
        }

        private TtsModuleService ttsModuleService() {
            return services.requireService(TtsModuleService.class);
        }

        private TtsVoiceLibraryService voiceLibraryService() {
            return services.requireService(TtsVoiceLibraryService.class);
        }

        private TtsModelService modelService() {
            return services.requireService(TtsModelService.class);
        }

        private TtsSettingsApplier settingsApplier() {
            return new TtsSettingsApplier(new TtsSettingsRuntimeActions() {
                @Override
                public void stopPlaybackResources() {
                    services.findService(TtsModuleService.class).ifPresent(service -> service.stopAll("tts disabled"));
                }

                @Override
                public void restartRuntime(RuntimeRefreshReason reason) {
                    services.requestRefresh(reason);
                }
            });
        }

        private void runOnClient(Runnable runnable) {
            scheduler.execute(runnable);
        }

        private void requestDownloadRefresh() {
            long now = System.currentTimeMillis();
            if (now - lastDownloadRefreshMillis < DOWNLOAD_REFRESH_INTERVAL_MILLIS) {
                return;
            }
            if (!downloadRefreshQueued.compareAndSet(false, true)) {
                return;
            }
            runOnClient(() -> {
                try {
                    lastDownloadRefreshMillis = System.currentTimeMillis();
                    refreshSettingsScreen();
                } finally {
                    downloadRefreshQueued.set(false);
                }
            });
        }

        private void refreshSettingsScreen() {
            uiHost.requestSettingsRefresh();
        }
    }

    private record TtsModelCardState(TtsModelInfo info, boolean known, boolean installed, boolean hasDirectory, boolean operationActive, boolean activeDownload, boolean paused, boolean cancelling) {
        private boolean canStartDownload() {
            return info != null && known && !installed && !operationActive;
        }

        private boolean canPauseDownload() {
            return activeDownload && !paused && !cancelling;
        }

        private boolean canResumeDownload() {
            return activeDownload && paused && !cancelling;
        }

        private boolean canCancelDownload() {
            return activeDownload && !cancelling;
        }

        private boolean canDeleteModel() {
            return info != null && known && hasDirectory && !operationActive;
        }

        private UiText statusLabel() {
            if (activeDownload) {
                if (cancelling) {
                    return tts("status.cancelling");
                }
                return paused ? tts("status.paused") : tts("status.downloading");
            }
            return common(!known ? "unknown" : (installed ? "downloaded" : "not_downloaded"));
        }
    }
}
