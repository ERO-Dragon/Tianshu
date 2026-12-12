package com.rheinmetal.tianshu.weaving.settings;

import com.rheinmetal.tianshu.weaving.settings.LlmReasoningProfile;
import com.rheinmetal.tianshu.weaving.settings.LlmReasoningWire;
import com.rheinmetal.tianshu.weaving.settings.WeavingConfiguration;
import com.rheinmetal.tianshu.weaving.settings.WeavingSettingsAccess;
import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink;
import com.rheinmetal.tianshu.client.api.settings.ModuleSettingsContext;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElement;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerHost;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerModel;
import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.host.ClientScheduler;
import com.rheinmetal.tianshu.client.host.ClientUiHost;
import com.rheinmetal.tianshu.client.settings.model.ModuleSettingsCategory;
import com.rheinmetal.tianshu.client.settings.model.ModuleSettingsPanelModel;
import com.rheinmetal.tianshu.client.settings.model.SettingsTemplateModel;
import com.rheinmetal.tianshu.client.settings.registry.TianshuSettingsRegistry;
import com.rheinmetal.tianshu.client.settings.session.ModuleSettingsSession;
import com.rheinmetal.tianshu.client.settings.session.SettingsCoordinator;
import com.rheinmetal.tianshu.client.settings.session.SettingsSaveResult;
import com.rheinmetal.tianshu.client.settings.session.SettingsValidationResult;
import com.rheinmetal.tianshu.weaving.LlmModelService;
import com.rheinmetal.tianshu.weaving.LlmModuleService;
import com.rheinmetal.tianshu.weaving.catalog.LlmModelCatalogClient;
import com.rheinmetal.tianshu.weaving.catalog.LlmModelCatalogKeySource;
import com.rheinmetal.tianshu.weaving.catalog.LlmModelCatalogResult;
import com.rheinmetal.tianshu.weaving.catalog.LlmModelCatalogState;
import com.rheinmetal.tianshu.weaving.settings.WeavingConfiguration;
import com.rheinmetal.tianshu.weaving.settings.WeavingModelEntry;
import com.rheinmetal.tianshu.weaving.settings.WeavingModelSpec;
import com.rheinmetal.tianshu.weaving.usage.LlmUsageLedger;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolExecutorManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The provider page as the player drives it: the form, the picker layer it describes, and what a save
 * does with either.
 *
 * <p>The page is built through {@link WeavingSettingsRegistrySource#register} and read through the very
 * templates the renderer consumes. The picker is read through the layer the page hands to a recording
 * host — the same description a window draws — so the whole flow (open, search, add, fetch, confirm,
 * cancel) runs without a game runtime, and the assertions are about what the window would show.
 */
final class LlmProviderEditorPanelTest {
    private static final String MODULE_ID = "module.weaving";
    private static final String TYPED_KEY = "sk-typed-into-the-editor";
    private static final String PROVIDERS_LIST = "llm.providers";
    private static final String EMBEDDING_GROUP = "llm.embedding";
    private static final String EDITOR_GROUP = "llm.providers.editor";
    private static final String EDITOR_MODEL_ROW = "llm.editor.active_model";
    private static final String CUSTOM_MODEL = "my-own-model";

    private static final ClientScheduler DIRECT_SCHEDULER = new ClientScheduler() {
        @Override
        public void execute(Runnable task) {
            task.run();
        }

        @Override
        public boolean isOnMainThread() {
            return true;
        }
    };

    private static final ClientUiHost NOOP_UI_HOST = new ClientUiHost() {
        @Override
        public void openSettings() {
        }

        @Override
        public void requestSettingsRefresh() {
        }

        @Override
        public void showStatus(UiText text, long durationMillis) {
        }
    };

    @TempDir
    Path gameDirectory;

    @Test
    void aKeyTypedOnlyIntoTheEditorIsAcceptedByThePageSaveAndWritten() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            // The reported scenario: the player types the key and presses the page-level 保存, never the
            // form's own one. Validation used to see an empty credential because it ran before the form
            // was applied.
            harness.runProviderAction("llm.provider.edit");
            harness.typeEditorText("llm.editor.api_key", TYPED_KEY);

            assertFalse(harness.session().dirty(), "typing into the form is not a staged change yet");
            harness.runEditorAction("llm.editor.save");
            assertTrue(harness.session().dirty(), "the form save is what stages the change");

            SettingsValidationResult validation = harness.session().validate();
            assertTrue(validation.success(),
                    () -> "the page save refused a credential that was just typed: " + validation.message().value());

            SettingsSaveResult saved = harness.session().save();
            assertTrue(saved.success(), () -> "the page save failed: " + saved.message().value());
            assertEquals(TYPED_KEY, harness.access().getLlmApiKey(WeavingModelEntry.LEGACY_ID),
                    "the credential typed into the editor must be written by the same click");
            assertEquals(List.of(WeavingModelEntry.LEGACY_ID), harness.access().entryIds(),
                    "the form replaced the edited provider instead of adding one");
            assertFalse(harness.editorOpen(), "committing the form closes it");
            assertEquals(1, harness.access().saveCount(), "the page save persists the profile once");
        }
    }

    @Test
    void rightColumnShowsEmbeddingAboveOverallUsage() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            assertEquals(List.of(EMBEDDING_GROUP, "llm.usage.overall", "llm.usage.actions"),
                    harness.column(1).stream().map(SettingsTemplateModel::id).toList());
        }
    }

    @Test
    void leftColumnContainsTheProviderListAndItsEditor() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            assertEquals(List.of(PROVIDERS_LIST, EDITOR_GROUP), harness.leftColumnIds());
            assertEquals("llm.providers.add.button",
                    harness.providers().footerActions().get(0).id(),
                    "the add button belongs to the provider list, not to a section of its own");

            harness.runProviderAction("llm.provider.edit");

            assertEquals(List.of(PROVIDERS_LIST, EDITOR_GROUP),
                    harness.leftColumnIds(),
                    "opening a form adds no section: the catalog is a layer, not a part of the page");
            assertEquals(0, harness.layerHost().opens(),
                    "and no layer is opened until the player asks for one");
        }
    }

    @Test
    void thePageIsTheEnableSwitchAndTheTwoColumns() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            assertEquals(List.of("llm.enabled", "llm.panel.layout"), harness.topLevelIds());
        }
    }

    /**
     * The vector model used to be a hard gate: without the file the two columns were not built at all,
     * so a cloud profile could not be configured until a local model had been downloaded. Chat is a
     * cloud lane and answers without retrieval, so the page must not make that trade.
     */
    @Test
    void aMissingVectorModelLeavesTheCloudProfileUsable() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            assertTrue(harness.template("llm.panel.layout").visible().getAsBoolean(),
                    "the columns are drawn even though no embedding file exists");
            assertNotNull(harness.providers(), "and the provider list is there to configure");
            assertEquals("tianshu.gui.llm.status.embedding_optional_note",
                    harness.embeddingHintKey(),
                    "the vector-model section states what stays unavailable instead of hiding the page");
        }
    }

    /**
     * Switching the module off used to grey the vector-model section only: the provider cards, the add
     * button and the editor stayed clickable, so an off module still offered controls for a lane nothing
     * would read. Every section below the switch follows it now.
     */
    @Test
    void switchingTheModuleOffDisablesEveryOtherControl() throws Exception {
        try (Harness harness = new Harness(gameDirectory, access -> access.setLlmEnabled(false))) {
            assertFalse(harness.template(EMBEDDING_GROUP).enabled().getAsBoolean(),
                    "the vector-model section is disabled");
            assertFalse(harness.template(PROVIDERS_LIST).enabled().getAsBoolean(),
                    "the provider list is disabled with the module");
            assertFalse(harness.footerAction("llm.providers.add.button").enabled().getAsBoolean(),
                    "so is the add button in the list footer");
            assertFalse(harness.template(EDITOR_GROUP).enabled().getAsBoolean(),
                    "and the editor section");
        }
    }

    @Test
    void aCloudProfileCanBeSavedWithoutTheVectorModel() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            harness.runProviderAction("llm.provider.edit");
            harness.typeEditorText("llm.editor.api_key", TYPED_KEY);
            harness.runEditorAction("llm.editor.save");

            SettingsValidationResult validation = harness.session().validate();
            assertTrue(validation.success(),
                    () -> "a missing embedding model must not refuse a cloud profile: "
                            + validation.message().value());

            SettingsSaveResult saved = harness.session().save();
            assertTrue(saved.success(), () -> "the page save failed: " + saved.message().value());
            assertEquals(TYPED_KEY, harness.access().getLlmApiKey(WeavingModelEntry.LEGACY_ID),
                    "the cloud profile is written even though no embedding file exists");
        }
    }

    @Test
    void theVectorModelSectionStatesTheModelItsStateAndItsDownload() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            SettingsTemplateModel.CompoundGroup embedding = harness.group(EMBEDDING_GROUP);
            assertNotNull(embedding, "the vector model has a section of its own");
            assertTrue(embedding.visible().getAsBoolean(), "and it is always on screen");

            assertEquals(List.of("llm.embedding.model", "llm.embedding.state", "llm.embedding.hint"),
                    embedding.statuses().stream().map(SettingsTemplateModel.StatusEntry::id).toList(),
                    "the section states which vector model, what its download is doing, and what a load "
                            + "on the card risks on this machine");

            SettingsTemplateModel.ActionEntry download = embedding.actions().get(0);
            assertEquals("llm.embedding.download", download.id(),
                    "the button comes first: it is the row's only action");
            assertEquals("tianshu.gui.llm.action.download_embedding", download.label().value(),
                    "and it offers a download while none was attempted");
        }
    }

    /**
     * The position button states the position that is actually configured, and keeps stating it.
     *
     * <p>It used to read a value the page captured once when it was built, so a configuration changed
     * underneath the page — a hand-edited file, a default that moved with an update, another page's save —
     * left the button on the old position for the rest of the session: the button said "CPU" while the
     * configuration said "GPU", and the next save wrote that stale value back. The three reads below all
     * happen in one page session, and 999 is the configured default (every layer on the card).
     */
    @Test
    void thePositionButtonStatesTheConfiguredPositionAndFollowsIt() throws Exception {
        try (Harness harness = new Harness(gameDirectory,
                access -> access.setLlmEmbeddingGpuLayers(WeavingConfiguration.EMBEDDING_GPU_LAYERS_ALL))) {
            assertEquals("tianshu.gui.llm.action.embedding_position_gpu", harness.positionArgumentKey(),
                    "999 offloads every layer, so the button has to say GPU");

            harness.access().setLlmEmbeddingGpuLayers(WeavingConfiguration.EMBEDDING_GPU_LAYERS_CPU);
            assertEquals("tianshu.gui.llm.action.embedding_position_cpu", harness.positionArgumentKey(),
                    "a page built when the configuration said CPU must not outlive that answer");

            harness.access().setLlmEmbeddingGpuLayers(WeavingConfiguration.EMBEDDING_GPU_LAYERS_ALL);
            assertEquals("tianshu.gui.llm.action.embedding_position_gpu", harness.positionArgumentKey(),
                    "and it follows the configuration back without a restart");
        }
    }

    /** A click stages the position: the button says so at once, and the save is what writes it. */
    @Test
    void clickingThePositionStagesItAndTheSaveWritesIt() throws Exception {
        try (Harness harness = new Harness(gameDirectory,
                access -> access.setLlmEmbeddingGpuLayers(WeavingConfiguration.EMBEDDING_GPU_LAYERS_ALL))) {
            harness.runEmbeddingAction("llm.embedding.position");

            assertEquals("tianshu.gui.llm.action.embedding_position_cpu", harness.positionArgumentKey(),
                    "the click has to show the position it staged");
            assertEquals(WeavingConfiguration.EMBEDDING_GPU_LAYERS_ALL,
                    harness.access().getLlmEmbeddingGpuLayers(),
                    "and it must not write anything by itself: the load costs a native reload");

            assertTrue(harness.session().save().success());

            assertEquals(WeavingConfiguration.EMBEDDING_GPU_LAYERS_CPU, harness.access().getLlmEmbeddingGpuLayers(),
                    "the page save applies the staged position");
        }
    }

    @Test
    void editingKeepsStoredEndpointCompatibility() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            String id = harness.firstProvider().id();
            LlmWireCompat compat = new LlmWireCompat(false, LlmWireCompat.MaxTokensField.MAX_COMPLETION_TOKENS);
            harness.access().setLlmWireCompat(id, compat);
            harness.runProviderAction("llm.provider.edit");
            harness.typeEditorText("llm.editor.api_key", TYPED_KEY);
            harness.runEditorAction("llm.editor.save");
            assertTrue(harness.session().save().success());
            assertEquals(compat, harness.access().getLlmWireCompat(id));
        }
    }

    @Test
    void globalSaveOnlyIncludesANewProviderAfterTheFormIsSaved() throws Exception {
        try (Harness harness = new Harness(gameDirectory,
                access -> access.setLlmApiKey(WeavingModelEntry.LEGACY_ID, "existing-key"))) {
            SettingsCoordinator page = harness.context.settingsCoordinator();
            var original = harness.access().getLlmModels();
            harness.footerAction("llm.providers.add.button").action().run();
            assertFalse(page.canSave());
            page.saveAll();
            assertEquals(0, harness.access().saveCount());
            assertEquals(original, harness.providers().items().get());

            var mode = (SettingsTemplateModel.SelectEntry<?>) harness.editor().options().stream()
                    .filter(option -> option.id().equals("llm.editor.mode")).findFirst().orElseThrow();
            harness.setEditorSelect(mode.id(), mode.values().get(1));
            harness.typeEditorText("llm.editor.api_key", TYPED_KEY);
            harness.setEditorSelect("llm.editor.context_window", Integer.valueOf(-1));
            harness.typeEditorText("llm.editor.context_window_custom", "1000");
            assertFalse(page.canSave());
            harness.runEditorAction("llm.editor.save");
            assertFalse(page.canSave());

            harness.runEmbeddingAction("llm.embedding.position");
            assertTrue(page.canSave());
            assertTrue(page.saveAll().success());
            assertEquals(WeavingConfiguration.EMBEDDING_GPU_LAYERS_CPU, harness.access().getLlmEmbeddingGpuLayers());
            assertEquals(original, harness.access().getLlmModels());
            assertTrue(harness.editorOpen());
            assertFalse(page.canSave());

            harness.typeEditorText("llm.editor.context_window_custom", "300000");
            harness.runEditorAction("llm.editor.save");
            assertFalse(harness.editorOpen());
            assertTrue(page.canSave());
            assertEquals(original, harness.access().getLlmModels());
            assertTrue(page.saveAll().success());
            var saved = harness.access().getLlmModels();
            assertEquals(original.size() + 1, saved.size());
            assertEquals(TYPED_KEY, harness.access().getLlmApiKey(saved.get(original.size()).id()));
            assertFalse(page.canSave());
        }
    }

    @Test
    void anUnconfirmedEditToAnExistingProviderNeitherBlocksNorJoinsAPageSave() throws Exception {
        try (Harness harness = new Harness(gameDirectory,
                access -> access.setLlmApiKey(WeavingModelEntry.LEGACY_ID, "stored-key"))) {
            SettingsCoordinator page = harness.context.settingsCoordinator();
            int originalWindow = harness.firstProvider().activeModel().contextWindowTokens();
            harness.runProviderAction("llm.provider.edit");
            harness.typeEditorText("llm.editor.api_key", TYPED_KEY);

            // The page becomes dirty through a setting that was actually confirmed. The form is
            // still open; it must neither block this save nor be carried along by it.
            harness.runEmbeddingAction("llm.embedding.position");

            assertTrue(page.canSave(), "the page has a confirmed change of its own");
            assertTrue(page.saveAll().success(), "an open form must not block the page save");
            assertTrue(harness.editorOpen(), "the form stays open and unsaved");
            assertEquals("stored-key", harness.access().getLlmApiKey(WeavingModelEntry.LEGACY_ID),
                    "the typed key was never part of the draft");
            assertEquals(originalWindow, harness.access().getLlmModels().get(0).activeModel().contextWindowTokens(),
                    "the stored model is untouched");
        }
    }

    @Test
    void theOfficialDeepSeekLadderOffersOnlyItsOwnLevels() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            harness.runProviderAction("llm.provider.edit");
            assertFalse(harness.session().dirty(), "opening the form alone does not dirty the page");
            harness.runEditorAction("llm.editor.reasoning_levels");
            var layer = harness.layerHost().layer();
            var checks = layer.element(LlmReasoningLevelsLayers.TIERS, SettingsLayerElement.Checks.class);
            assertEquals(List.of("off", "effort.low", "effort.high", "effort.max"),
                    checks.options().stream().map(SettingsLayerElement.Check::id).toList(),
                    "the official DeepSeek endpoint defines off/low/high/max, not the OpenAI five");
            layer.onClosed().run();
        }
    }

    @Test
    void theUsageSectionExposesAResetAction() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            SettingsTemplateModel usage = harness.template("llm.usage.actions");
            assertTrue(usage instanceof SettingsTemplateModel.ActionGroup, "the usage section owns its reset action");
            var group = (SettingsTemplateModel.ActionGroup) usage;
            assertEquals(List.of("llm.usage.reset"),
                    group.entries().stream().map(SettingsTemplateModel.ActionEntry::id).toList());
            assertTrue(group.entries().get(0).enabled().getAsBoolean());
        }
    }

    @Test
    void newCustomProviderUsesOnlyItsCheckedLevels() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            harness.footerAction("llm.providers.add.button").action().run();
            SettingsTemplateModel.SelectEntry<?> mode = (SettingsTemplateModel.SelectEntry<?>) harness.editor()
                    .options().stream().filter(option -> option.id().equals("llm.editor.mode")).findFirst().orElseThrow();
            harness.setEditorSelect(mode.id(), mode.values().get(1));
            harness.typeEditorText("llm.editor.base_url", "https://relay.example.test/v1");
            harness.chooseTiers(true, "effort.low", "effort.high");
            harness.runEditorAction("llm.editor.save");
            harness.runProviderAction(1, "llm.provider.edit");
            assertTrue(harness.session().save().success());
            String id = harness.access().getLlmModels().get(1).id();
            assertEquals(new LlmReasoningProfile(LlmReasoningWire.DEEPSEEK_THINKING, false, List.of("low", "high"), 0),
                    harness.access().getLlmModels().get(1).activeModel().reasoning(),
                    "the wire follows the model: the default model here is a DeepSeek one");
            assertNull(harness.access().getLlmWireCompat(id));

            harness.runProviderAction(1, "llm.provider.edit");
            harness.chooseTiers(false, "off");
            harness.chooseTiers(true);
            harness.runEditorAction("llm.editor.save");
            assertTrue(harness.session().save().success());
            assertEquals(LlmReasoningProfile.NONE, harness.access().getLlmModels().get(1).activeModel().reasoning(),
                    "clearing every tier stores 'no control' instead of falling back to the model's preset");
        }
    }

    @Test
    void aLegacyLadderMigratesOnlyToExistingModelsAndEachSelectionIsIndependent() throws Exception {
        var old = new LlmReasoningProfile(LlmReasoningWire.OPENAI_EFFORT, true, List.of(), 0);
        try (Harness harness = new Harness(gameDirectory, access -> {
            access.seedProviders(List.of(new WeavingModelEntry("relay", "relay", "custom", "https://relay.test/v1",
                    List.of(WeavingModelSpec.of("alpha"), WeavingModelSpec.of("beta")), "alpha")));
            access.setLlmReasoningProfile("relay", old);
        })) {
            harness.runProviderAction("llm.provider.edit");
            var picker = harness.openPickerLayer();
            picker.select("beta");
            picker.click(LlmModelPickerLayers.ACTION_CONFIRM);
            harness.chooseTiers(true, "effort.high");
            picker = harness.openPickerLayer();
            picker.addCustomModel("gamma");
            picker.click(LlmModelPickerLayers.ACTION_CONFIRM);
            harness.runEditorAction("llm.editor.save");
            assertTrue(harness.session().save().success());

            List<WeavingModelSpec> saved = harness.firstProvider().models();
            assertEquals(old, saved.get(0).reasoning());
            assertEquals(List.of("high"), saved.get(1).reasoning().levels());
            assertFalse(saved.get(1).reasoning().includesNoThinking());
            assertNull(saved.get(2).reasoning());
            assertNull(harness.access().getLlmReasoningProfile("relay"));
        }
    }

    @Test
    void reopeningThePickerRetainsConfirmedTiersAndDiscardsCancelledChanges() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            harness.runProviderAction("llm.provider.edit");
            harness.chooseTiers(true, "off", "effort.low");
            harness.chooseTiers(false, "effort.high");
            harness.runEditorAction("llm.editor.reasoning_levels");
            var layer = harness.layerHost().layer();
            var checks = layer.element(LlmReasoningLevelsLayers.TIERS, SettingsLayerElement.Checks.class);
            assertEquals(List.of("off", "effort.low"), checks.options().stream()
                    .filter(SettingsLayerElement.Check::isSelected).map(SettingsLayerElement.Check::id).toList());
            layer.onClosed().run();
            harness.runEditorAction("llm.editor.save");
            assertTrue(harness.session().save().success());
            LlmReasoningProfile saved = harness.firstProvider().activeModel().reasoning();
            assertTrue(saved.includesNoThinking());
            assertEquals(List.of("low"), saved.levels());
        }
    }

    @Test
    void anUntouchedFormStoresNoWireCompatibilityOverride() throws Exception {
        try (Harness harness = new Harness(gameDirectory, access -> access.seedProviders(List.of(
                new WeavingModelEntry("alpha", "alpha", "deepseek", "https://relay.example.test/v1",
                        List.of(new WeavingModelSpec("model-alpha", "model-alpha", 102_400)), "model-alpha"))))) {
            harness.runProviderAction(0, "llm.provider.edit");
            harness.runEditorAction("llm.editor.save");

            assertTrue(harness.session().save().success());
            assertNull(harness.access().getLlmWireCompat("alpha"),
                    "inheriting the provider default means no override is written");
        }
    }

    @Test
    void theFormWritesTheModelCapacityAndACustomLadder() throws Exception {
        try (Harness harness = new Harness(gameDirectory, access -> access.seedProviders(List.of(
                new WeavingModelEntry("alpha", "alpha", "deepseek", "https://api.deepseek.com/v1",
                        List.of(new WeavingModelSpec("deepseek-flash", "deepseek-flash", 51_200)), "deepseek-flash"))))) {
            harness.runProviderAction(0, "llm.provider.edit");
            harness.setEditorSelect("llm.editor.context_window", Integer.valueOf(204_800));
            harness.chooseTiers(true, "off", "effort.max");
            harness.runEditorAction("llm.editor.save");

            SettingsSaveResult saved = harness.session().save();
            assertTrue(saved.success(), () -> "the page save failed: " + saved.message().value());

            WeavingModelEntry alpha = harness.access().getLlmModels().get(0);
            assertEquals(204_800, alpha.activeModel().contextWindowTokens(),
                    "the capacity chosen in the form belongs to the model in use");

            LlmReasoningProfile ladder = harness.firstProvider().activeModel().reasoning();
            assertNotNull(ladder, "a ladder that differs from the shipped profile is stored on the model");
            assertEquals(LlmReasoningWire.DEEPSEEK_THINKING, ladder.wire());
            assertTrue(ladder.includesNoThinking());
            assertEquals(List.of("max"), ladder.levels());
        }
    }

    @Test
    void anUntouchedFormStoresNoLadderOverride() throws Exception {
        try (Harness harness = new Harness(gameDirectory, access -> access.seedProviders(List.of(
                new WeavingModelEntry("alpha", "alpha", "deepseek", "https://api.deepseek.com/v1",
                        List.of(new WeavingModelSpec("deepseek-flash", "deepseek-flash", 102_400)), "deepseek-flash"))))) {
            harness.runProviderAction(0, "llm.provider.edit");
            harness.typeEditorText("llm.editor.api_key", TYPED_KEY);
            harness.runEditorAction("llm.editor.save");

            assertTrue(harness.session().save().success());
            assertNull(harness.firstProvider().activeModel().reasoning(),
                    "inheriting the profile means no override is written");
        }
    }

    @Test
    void theEditorIsTheFormAndOneReadOnlyModelLineWithOneButton() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            harness.runProviderAction("llm.provider.edit");

            List<String> optionIds = harness.editor().options().stream()
                    .map(SettingsTemplateModel.OptionEntry::id)
                    .toList();
            assertEquals(List.of("llm.editor.mode", "llm.editor.provider", "llm.editor.name",
                            "llm.editor.base_url", "llm.editor.api_key", "llm.editor.api_style", "llm.editor.context_window",
                            "llm.editor.context_window_custom"), optionIds,
                    "the editor exposes the connection, model capacity and reasoning levels: " + optionIds);

            List<String> actionIds = harness.editor().actions().stream()
                    .map(SettingsTemplateModel.ActionEntry::id)
                    .toList();
            assertTrue(actionIds.contains("llm.editor.choose_model"),
                    "one button opens the layer: " + actionIds);

            assertEquals(harness.firstProvider().activeModelId(), harness.editorStatusValue(EDITOR_MODEL_ROW),
                    "the model in use is stated once, read-only");

            assertTrue(harness.allTemplates().stream()
                            .noneMatch(template -> template instanceof SettingsTemplateModel.ToggleGroup),
                    "the model rows carry no switches");
        }
    }

    @Test
    void openingThePickerDescribesOneLayerAndLeavesThePageAlone() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            harness.runProviderAction("llm.provider.edit");
            String original = harness.editorStatusValue(EDITOR_MODEL_ROW);

            LayerDriver picker = harness.openPickerLayer();

            assertEquals("tianshu.gui.llm.section.model_picker", picker.titleKey(),
                    "the layer is titled for the player");
            assertEquals(List.of(original), picker.rows(), "the layer lists this provider's catalog");
            assertEquals(original, picker.selected(), "with the model in use checked out");
            assertTrue(picker.statusKey().isEmpty(), "and nothing to report before the player asks");

            assertTrue(harness.editorOpen(), "the form stays where it was while the layer is open");
            assertEquals(List.of(PROVIDERS_LIST, EDITOR_GROUP),
                    harness.leftColumnIds(),
                    "the page under the layer is untouched");
        }
    }

    @Test
    void searchNarrowsTheLayerListWithoutApplyStep() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            harness.runProviderAction("llm.provider.edit");
            LayerDriver picker = harness.openPickerLayer();
            String original = picker.selected();
            picker.addCustomModel(CUSTOM_MODEL);

            assertEquals(List.of(original, CUSTOM_MODEL), picker.rows(), "the catalog is unfiltered");

            picker.search("own");
            assertEquals(List.of(CUSTOM_MODEL), picker.rows(),
                    "the framework narrows the list, with no apply step");
            assertEquals(CUSTOM_MODEL, picker.selected(),
                    "filtering changes what is listed, not what is checked out");

            picker.search("no-such-model");
            assertTrue(picker.rows().isEmpty(), "a term that matches nothing lists nothing");

            picker.search("");
            assertEquals(List.of(original, CUSTOM_MODEL), picker.rows(), "clearing the term restores it");
        }
    }

    @Test
    void aCustomModelIsAddedAndCheckedOutByTheLayer() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            harness.runProviderAction("llm.provider.edit");
            LayerDriver picker = harness.openPickerLayer();

            assertFalse(picker.actionEnabled(LlmModelPickerLayers.ACTION_ADD_CUSTOM),
                    "an empty field cannot become a model");

            picker.typeCustomModel(CUSTOM_MODEL);
            assertTrue(picker.actionEnabled(LlmModelPickerLayers.ACTION_ADD_CUSTOM), "a new id can");
            picker.click(LlmModelPickerLayers.ACTION_ADD_CUSTOM);

            assertTrue(picker.rows().contains(CUSTOM_MODEL), "the model joins the catalog");
            assertEquals(CUSTOM_MODEL, picker.selected(), "and is the one checked out");
            assertEquals("", picker.customModelText(), "the field is cleared for the next one");

            picker.typeCustomModel(CUSTOM_MODEL);
            assertFalse(picker.actionEnabled(LlmModelPickerLayers.ACTION_ADD_CUSTOM),
                    "the same id cannot be added twice");
        }
    }

    @Test
    void confirmingWritesTheModelInUseIntoTheFormAndStillNeedsThePageSave() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            harness.runProviderAction("llm.provider.edit");
            LayerDriver picker = harness.openPickerLayer();
            picker.addCustomModel(CUSTOM_MODEL);
            harness.typeEditorText("llm.editor.api_key", TYPED_KEY);

            assertEquals(0, harness.access().saveCount(), "nothing is written while the layer is open");

            picker.click(LlmModelPickerLayers.ACTION_CONFIRM);

            assertEquals(CUSTOM_MODEL, harness.editorStatusValue(EDITOR_MODEL_ROW),
                    "确认 puts the checked-out model into the form");
            assertEquals(0, harness.access().saveCount(), "the form is draft state, not configuration");

            harness.runEditorAction("llm.editor.save");
            assertFalse(harness.editorOpen(), "the form save closes the form");
            SettingsValidationResult validation = harness.session().validate();
            assertTrue(validation.success(), () -> "the page save refused the confirmed model: "
                    + validation.message().value());
            assertTrue(harness.session().save().success());

            WeavingModelEntry stored = harness.firstProvider();
            assertEquals(CUSTOM_MODEL, stored.activeModelId(), "the confirmed model is the active one");
            assertTrue(stored.models().stream().anyMatch(spec -> spec.modelId().equals(CUSTOM_MODEL)),
                    "and it is part of the stored catalog");
            assertEquals(1, harness.access().saveCount());
        }
    }

    @Test
    void cancellingEndsTheSessionWithoutChangingTheForm() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            harness.runProviderAction("llm.provider.edit");
            String original = harness.editorStatusValue(EDITOR_MODEL_ROW);

            LayerDriver picker = harness.openPickerLayer();
            picker.addCustomModel(CUSTOM_MODEL);
            picker.click(LlmModelPickerLayers.ACTION_CANCEL);

            assertEquals(original, harness.editorStatusValue(EDITOR_MODEL_ROW),
                    "取消 leaves the model in use alone");

            LayerDriver reopened = harness.openPickerLayer();
            assertEquals(2, harness.layerHost().opens(), "the cancelled session ended, so a new layer can open");
            assertFalse(reopened.rows().contains(CUSTOM_MODEL), "and the model it added went with it");
        }
    }

    @Test
    void anUnconfirmedSelectionIsNotPartOfThePageSave() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            harness.runProviderAction("llm.provider.edit");
            String original = harness.editorStatusValue(EDITOR_MODEL_ROW);
            harness.typeEditorText("llm.editor.api_key", TYPED_KEY);
            LayerDriver picker = harness.openPickerLayer();
            picker.addCustomModel(CUSTOM_MODEL);

            assertTrue(harness.session().save().success(), "the page save itself still finishes the form");

            WeavingModelEntry stored = harness.firstProvider();
            assertEquals(original, stored.activeModelId(),
                    "a selection the player never confirmed is not state and is not saved");
            assertFalse(stored.models().stream().anyMatch(spec -> spec.modelId().equals(CUSTOM_MODEL)),
                    "and the model it added is not in the stored catalog either");
        }
    }

    @Test
    void fetchingUsesTheKeyTypedIntoTheFormBeforeAnythingIsSaved() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            harness.runProviderAction("llm.provider.edit");
            harness.typeEditorText("llm.editor.api_key", TYPED_KEY);
            LayerDriver picker = harness.openPickerLayer();

            picker.click(LlmModelPickerLayers.ACTION_FETCH);

            assertEquals(1, harness.catalog().requests().size(), "one fetch, one request");
            RecordingCatalogClient.Request request = harness.catalog().requests().get(0);
            assertEquals(TYPED_KEY, request.apiKey(),
                    "the credential typed into the form is spent even though nothing was applied");
            assertEquals(LlmModelCatalogKeySource.TYPED, request.keySource());
            assertTrue(harness.access().getLlmApiKey(WeavingModelEntry.LEGACY_ID).isEmpty(),
                    "a fetch is not a save: it writes no credential");
            assertEquals(List.of("fetched-a", "fetched-b"), picker.rows(), "the answer fills the list");
            assertEquals("tianshu.gui.llm.catalog.fetched", picker.statusKey(),
                    "and the layer reports what it got");
        }
    }

    @Test
    void aManualWindowCanBeTypedInsteadOfATier() throws Exception {
        try (Harness harness = new Harness(gameDirectory, access -> access.seedProviders(List.of(
                new WeavingModelEntry("alpha", "alpha", "deepseek", "https://relay.example.test/v1",
                        List.of(new WeavingModelSpec("model-alpha", "model-alpha", 102_400)), "model-alpha"))))) {
            harness.runProviderAction(0, "llm.provider.edit");
            harness.setEditorSelect("llm.editor.context_window", Integer.valueOf(-1));
            harness.typeEditorText("llm.editor.context_window_custom", "300000");

            harness.runEditorAction("llm.editor.save");
            SettingsSaveResult saved = harness.session().save();
            assertTrue(saved.success(), () -> "the page save failed: " + saved.message().value());
            assertEquals(300_000, harness.access().getLlmModels().get(0).activeModel().contextWindowTokens(),
                    "a value between tiers is saved exactly as typed");
        }
    }

    @Test
    void aManualWindowOutsideTheRangeIsRejected() throws Exception {
        try (Harness harness = new Harness(gameDirectory, access -> access.seedProviders(List.of(
                new WeavingModelEntry("alpha", "alpha", "deepseek", "https://relay.example.test/v1",
                        List.of(new WeavingModelSpec("model-alpha", "model-alpha", 102_400)), "model-alpha"))))) {
            harness.runProviderAction(0, "llm.provider.edit");
            harness.setEditorSelect("llm.editor.context_window", Integer.valueOf(-1));
            harness.typeEditorText("llm.editor.context_window_custom", "1000");

            harness.runEditorAction("llm.editor.save");

            assertTrue(harness.editorOpen(), "an invalid window keeps the form open");
            assertFalse(harness.session().dirty(), "nothing was staged");
            assertEquals(102_400, harness.access().getLlmModels().get(0).activeModel().contextWindowTokens(),
                    "a window below the floor must not reach the catalog");
            assertTrue(harness.session().save().success(),
                    "the page has nothing to save and must not be blocked by the form");
        }
    }

    @Test
    void aFetchedModelTakesItsWindowFromThePresetCatalog() throws Exception {
        try (Harness harness = new Harness(gameDirectory, access -> access.seedProviders(List.of(
                new WeavingModelEntry("alpha", "alpha", "openai", "https://relay.example.test/v1",
                        List.of(new WeavingModelSpec("relay-model", "relay-model", 102_400)), "relay-model"))))) {
            harness.runProviderAction(0, "llm.provider.edit");
            harness.catalog().answer(LlmModelCatalogResult.success(List.of("gpt-5.4-mini", "gpt-9-unknown")));

            LayerDriver picker = harness.openPickerLayer();
            picker.click(LlmModelPickerLayers.ACTION_FETCH);
            picker.select("gpt-5.4-mini");
            picker.click(LlmModelPickerLayers.ACTION_CONFIRM);
            harness.runEditorAction("llm.editor.save");

            SettingsSaveResult saved = harness.session().save();
            assertTrue(saved.success(), () -> "the page save failed: " + saved.message().value());

            WeavingModelEntry entry = harness.access().getLlmModels().get(0);
            for (WeavingModelSpec spec : entry.models()) {
                if (spec.modelId().equals("gpt-5.4-mini")) {
                    assertEquals(400_000, spec.contextWindowTokens(),
                            "a model the preset catalog lists keeps its declared window");
                } else if (spec.modelId().equals("gpt-9-unknown")) {
                    assertEquals(WeavingContextTiers.defaultWindow(), spec.contextWindowTokens(),
                            "a model outside the catalog falls back to the single 200K declaration");
                }
            }
        }
    }

    @Test
    void fetchingIsAttemptedWithoutAnyKeySoTheProviderDecides() throws Exception {
        try (Harness harness = new Harness(gameDirectory)) {
            harness.catalog().answer(LlmModelCatalogResult.failure(LlmModelCatalogState.UNAUTHORIZED, "401"));
            harness.runProviderAction("llm.provider.edit");
            LayerDriver picker = harness.openPickerLayer();

            picker.click(LlmModelPickerLayers.ACTION_FETCH);

            assertEquals(1, harness.catalog().requests().size(),
                    "a blank key is not a reason to skip the request");
            assertEquals("", harness.catalog().requests().get(0).apiKey());
            assertEquals(LlmModelCatalogKeySource.NONE, harness.catalog().requests().get(0).keySource());
            assertEquals("tianshu.gui.llm.catalog.unauthorized", picker.statusKey(),
                    "the provider's refusal is reported as a refusal");
            assertEquals(List.of("401"), picker.statusArguments());
        }
    }

    @Test
    void everyCatalogFailureRendersItsOwnSentence() throws Exception {
        Map<LlmModelCatalogState, String> expected = new LinkedHashMap<>();
        expected.put(LlmModelCatalogState.UNAUTHORIZED, "tianshu.gui.llm.catalog.unauthorized");
        expected.put(LlmModelCatalogState.HTTP_ERROR, "tianshu.gui.llm.catalog.http_error");
        expected.put(LlmModelCatalogState.MALFORMED_RESPONSE, "tianshu.gui.llm.catalog.malformed");
        expected.put(LlmModelCatalogState.NETWORK_ERROR, "tianshu.gui.llm.catalog.network_error");
        expected.put(LlmModelCatalogState.CREDENTIAL_NOT_SENDABLE,
                "tianshu.gui.llm.catalog.credential_not_sendable");
        expected.put(LlmModelCatalogState.MISSING_ENDPOINT, "tianshu.gui.llm.catalog.missing_endpoint");
        expected.put(LlmModelCatalogState.EMPTY, "tianshu.gui.llm.catalog.empty");

        for (Map.Entry<LlmModelCatalogState, String> entry : expected.entrySet()) {
            try (Harness harness = new Harness(gameDirectory)) {
                harness.catalog().answer(LlmModelCatalogResult.failure(entry.getKey(), "403"));
                harness.runProviderAction("llm.provider.edit");
                LayerDriver picker = harness.openPickerLayer();

                picker.click(LlmModelPickerLayers.ACTION_FETCH);

                assertEquals(entry.getValue(), picker.statusKey(),
                        "state " + entry.getKey() + " must read as itself");
            }
        }
    }

    @Test
    void aKeyTypedIntoAnUnconfirmedFormDoesNotSatisfyPageValidation() throws Exception {
        try (Harness harness = new Harness(gameDirectory, access -> {
            // Two providers: the active one has no credential, and the form is open on the other.
            access.seedProviders(List.of(
                    new WeavingModelEntry("alpha", "alpha", "deepseek", "https://api.deepseek.com/v1",
                            List.of(new WeavingModelSpec("model-alpha", "model-alpha", 102_400)), "model-alpha"),
                    new WeavingModelEntry("beta", "beta", "deepseek", "https://api.deepseek.com/v1",
                            List.of(new WeavingModelSpec("model-beta", "model-beta", 102_400)), "model-beta")));
        })) {
            harness.runProviderAction(1, "llm.provider.edit");

            assertEquals("tianshu.gui.llm.validation.missing_api_key",
                    harness.session().validate().message().value(),
                    "nothing was typed, so the player is asked for a key");

            harness.typeEditorText("llm.editor.api_key", TYPED_KEY);

            assertEquals("tianshu.gui.llm.validation.missing_api_key",
                    harness.session().validate().message().value(),
                    "an unconfirmed form is not a draft, so its key cannot satisfy the page");

            harness.runEditorAction("llm.editor.save");

            assertEquals("tianshu.gui.llm.validation.missing_api_key",
                    harness.session().validate().message().value(),
                    "even a staged key belongs to beta, while the active provider is alpha");
        }
    }

    /** Drives one described layer the way a window would: reads the list, types, clicks buttons. */
    private static final class LayerDriver {
        private final SettingsLayerModel layer;

        private LayerDriver(SettingsLayerModel layer) {
            this.layer = layer;
        }

        private String titleKey() {
            return layer.title().value();
        }

        private List<String> rows() {
            return list().visibleItems();
        }

        private String selected() {
            return list().currentSelection();
        }

        private void search(String term) {
            SettingsLayerElement.List.Search field = list().search();
            assertNotNull(field, "the picker list is not searchable");
            field.setTerm().accept(term);
        }

        /** Clicks one row of the model list, the same intent the window's selection calls. */
        private void select(String modelId) {
            list().onSelect().accept(modelId);
        }

        private String customModelText() {
            return text(LlmModelPickerLayers.CUSTOM_MODEL).currentValue();
        }

        private void typeCustomModel(String value) {
            text(LlmModelPickerLayers.CUSTOM_MODEL).setter().accept(value);
        }

        private void addCustomModel(String value) {
            typeCustomModel(value);
            click(LlmModelPickerLayers.ACTION_ADD_CUSTOM);
        }

        private boolean actionEnabled(String actionId) {
            return action(actionId).isEnabled();
        }

        private void click(String actionId) {
            SettingsLayerElement.Action action = action(actionId);
            assertTrue(action.isEnabled(), () -> "action " + actionId + " is disabled");
            action.run().run();
            if (action.closesLayer()) {
                // A window runs the description's close hook after a closing action; mirror that here.
                layer.onClosed().run();
            }
        }

        private String statusKey() {
            return status().currentText().value();
        }

        private List<Object> statusArguments() {
            return status().currentText().arguments();
        }

        private SettingsLayerElement.List list() {
            SettingsLayerElement.List list = layer.element(LlmModelPickerLayers.MODELS,
                    SettingsLayerElement.List.class);
            assertNotNull(list, "the layer has no model list");
            return list;
        }

        private SettingsLayerElement.Text text(String id) {
            SettingsLayerElement.Text text = layer.element(id, SettingsLayerElement.Text.class);
            assertNotNull(text, "the layer has no text element " + id);
            return text;
        }

        private SettingsLayerElement.Status status() {
            SettingsLayerElement.Status status = layer.element(LlmModelPickerLayers.STATUS,
                    SettingsLayerElement.Status.class);
            assertNotNull(status, "the layer has no status line");
            return status;
        }

        private SettingsLayerElement.Action action(String actionId) {
            SettingsLayerElement.Actions actions = layer.element(LlmModelPickerLayers.ACTIONS,
                    SettingsLayerElement.Actions.class);
            assertNotNull(actions, "the layer has no action row");
            for (SettingsLayerElement.Action action : actions.actions()) {
                if (action.id().equals(actionId)) {
                    return action;
                }
            }
            return fail("the layer has no action " + actionId);
        }
    }

    /** The window layer as the page sees it: it records the description it was handed. */
    private static final class RecordingLayerHost implements SettingsLayerHost {
        private SettingsLayerModel layer;
        private int opens;

        @Override
        public void open(SettingsLayerModel layer) {
            this.layer = layer;
            this.opens++;
        }

        private SettingsLayerModel layer() {
            assertNotNull(layer, "no layer was opened");
            return layer;
        }

        private int opens() {
            return opens;
        }
    }

    /** The page plus everything it needs, built without a game runtime. */
    private static final class Harness implements AutoCloseable {
        private final FakeAccess access;
        private final ProtocolExecutorManager executors;
        private final RecordingCatalogClient catalog = new RecordingCatalogClient();
        private final RecordingLayerHost layerHost = new RecordingLayerHost();
        private final ModuleSettingsContext context;
        private final ModuleSettingsCategory category;

        private Harness(Path gameDirectory) {
            this(gameDirectory, null);
        }

        private Harness(Path gameDirectory, Consumer<FakeAccess> seed) {
            this.access = new FakeAccess(gameDirectory);
            if (seed != null) {
                seed.accept(access);
            }
            this.executors = new ProtocolExecutorManager(Runnable::run);
            LlmModuleService moduleService = new LlmModuleService(access, new LlmUsageLedger());
            moduleService.bindModelCatalogClient(catalog);
            LlmModelService modelService = new LlmModelService(new FakeGameEnvironment(gameDirectory), access, executors);
            SettingsCoordinator coordinator = new SettingsCoordinator();
            this.context = new ModuleSettingsContext() {
                @Override
                public SettingsCoordinator settingsCoordinator() {
                    return coordinator;
                }

                @Override
                public void showStatus(UiText message, long durationMillis) {
                }
            };
            TianshuSettingsRegistry registry = new TianshuSettingsRegistry();
            new WeavingSettingsRegistrySource(null, access, DIRECT_SCHEDULER, NOOP_UI_HOST, layerHost)
                    .register(registry, context, moduleService, modelService);
            this.category = registry.find(MODULE_ID);
        }

        private FakeAccess access() {
            return access;
        }

        private RecordingCatalogClient catalog() {
            return catalog;
        }

        private RecordingLayerHost layerHost() {
            return layerHost;
        }

        private ModuleSettingsSession session() {
            return context.settingsSessions().find(MODULE_ID);
        }

        /** Presses 选择模型… and hands back a driver for the layer the page described. */
        private LayerDriver openPickerLayer() {
            runEditorAction("llm.editor.choose_model");
            return new LayerDriver(layerHost.layer());
        }

        private WeavingModelEntry firstProvider() {
            SettingsTemplateModel.ListGroup<WeavingModelEntry> providers = providers();
            assertNotNull(providers, "the page has no provider list");
            return providers.items().get().get(0);
        }

        private List<SettingsTemplateModel> column(int index) {
            for (SettingsTemplateModel template : templates()) {
                if (template instanceof SettingsTemplateModel.Columns columns) {
                    return columns.columns().get(index);
                }
            }
            return fail("the page has no columns layout");
        }

        private List<String> leftColumnIds() {
            return column(0).stream().map(SettingsTemplateModel::id).toList();
        }

        /** Top-level row ids in render order; a columns group counts as one row. */
        private List<String> topLevelIds() {
            return templates().stream().map(SettingsTemplateModel::id).toList();
        }

        private boolean editorOpen() {
            SettingsTemplateModel.CompoundGroup editor = editor();
            return editor != null && editor.visible().getAsBoolean();
        }

        private SettingsTemplateModel.CompoundGroup editor() {
            return group(EDITOR_GROUP);
        }

        /** One compound section by id, or {@code null} when the page has none. */
        private SettingsTemplateModel.CompoundGroup group(String id) {
            SettingsTemplateModel template = template(id);
            return template instanceof SettingsTemplateModel.CompoundGroup compound ? compound : null;
        }

        /** The whole template tree, columns included, in render order. */
        private List<SettingsTemplateModel> allTemplates() {
            List<SettingsTemplateModel> flattened = new ArrayList<>();
            collect(templates(), flattened);
            return List.copyOf(flattened);
        }

        private static void collect(List<SettingsTemplateModel> templates, List<SettingsTemplateModel> into) {
            for (SettingsTemplateModel template : templates) {
                if (template == null) {
                    continue;
                }
                into.add(template);
                if (template instanceof SettingsTemplateModel.Columns columns) {
                    for (List<SettingsTemplateModel> column : columns.columns()) {
                        collect(column, into);
                    }
                }
            }
        }

        private SettingsTemplateModel template(String id) {
            for (SettingsTemplateModel template : allTemplates()) {
                if (template.id().equals(id)) {
                    return template;
                }
            }
            return null;
        }

        /** A fresh build of the page, exactly as the renderer rebuilds it on every refresh. */
        private List<SettingsTemplateModel> templates() {
            ModuleSettingsPanelModel panel = new ModuleSettingsPanelModel();
            category.panelFactory().build(panel, context);
            return panel.templates();
        }

        @SuppressWarnings("unchecked")
        private SettingsTemplateModel.ListGroup<WeavingModelEntry> providers() {
            SettingsTemplateModel template = template(PROVIDERS_LIST);
            return template instanceof SettingsTemplateModel.ListGroup<?> list
                    ? (SettingsTemplateModel.ListGroup<WeavingModelEntry>) list
                    : null;
        }

        private void runProviderAction(String actionId) {
            runProviderAction(0, actionId);
        }

        private void runProviderAction(int index, String actionId) {
            SettingsTemplateModel.ListGroup<WeavingModelEntry> providers = providers();
            assertNotNull(providers, "the page has no provider list");
            WeavingModelEntry entry = providers.items().get().get(index);
            for (SettingsTemplateModel.ItemActionEntry<WeavingModelEntry> action : providers.itemActions().apply(entry)) {
                if (action.id().equals(actionId)) {
                    action.action().accept(entry);
                    return;
                }
            }
            fail("the provider card has no action " + actionId);
        }

        private void chooseTiers(boolean confirm, String... ids) {
            runEditorAction("llm.editor.reasoning_levels");
            SettingsLayerModel layer = layerHost.layer();
            List<String> checked = List.of(ids);
            var choices = layer.element(LlmReasoningLevelsLayers.TIERS, SettingsLayerElement.Checks.class);
            List<String> options = choices.options().stream().map(SettingsLayerElement.Check::id).toList();
            assertEquals("off", options.get(0), "the off slot leads every ladder");
            assertTrue(options.containsAll(checked), () -> "missing checked levels in " + options);
            for (var choice : choices.options()) {
                choice.setSelected().accept(checked.contains(choice.id()));
            }
            var actions = layer.element(LlmReasoningLevelsLayers.ACTIONS, SettingsLayerElement.Actions.class);
            String id = confirm ? LlmReasoningLevelsLayers.ACTION_CONFIRM : LlmReasoningLevelsLayers.ACTION_CANCEL;
            var action = actions.actions().stream().filter(button -> button.id().equals(id)).findFirst().orElseThrow();
            assertTrue(action.closesLayer());
            action.run().run();
            layer.onClosed().run();
        }

        private void runEditorAction(String actionId) {
            SettingsTemplateModel.CompoundGroup editor = editor();
            assertNotNull(editor, "no editor section to act on");
            for (SettingsTemplateModel.ActionEntry action : editor.actions()) {
                if (action.id().equals(actionId)) {
                    assertTrue(action.enabled().getAsBoolean(), () -> actionId + " is disabled");
                    action.action().run();
                    return;
                }
            }
            fail("the editor has no action " + actionId);
        }

        /** Presses a button of the vector-model section: the download and the load position live there. */
        private void runEmbeddingAction(String actionId) {
            SettingsTemplateModel.CompoundGroup embedding = group(EMBEDDING_GROUP);
            assertNotNull(embedding, "no vector-model section to act on");
            for (SettingsTemplateModel.ActionEntry action : embedding.actions()) {
                if (action.id().equals(actionId)) {
                    assertTrue(action.enabled().getAsBoolean(), () -> actionId + " is disabled");
                    action.action().run();
                    return;
                }
            }
            fail("the vector model section has no action " + actionId);
        }

        /**
         * The language key of the position button's slot: the button is one sentence whose only variable is
         * the position, so the slot is exactly what the player reads.
         */
        private String positionArgumentKey() {
            SettingsTemplateModel.CompoundGroup embedding = group(EMBEDDING_GROUP);
            assertNotNull(embedding, "the vector model has a section of its own");
            for (SettingsTemplateModel.ActionEntry action : embedding.actions()) {
                if (action.id().equals("llm.embedding.position")) {
                    assertEquals("tianshu.gui.llm.action.embedding_position", action.label().value(),
                            "the button states the position in one slot");
                    return ((UiText) action.label().arguments().get(0)).value();
                }
            }
            return fail("the vector model section has no position button");
        }

        /** One of the provider list's own footer buttons, such as the add-provider action. */
        private SettingsTemplateModel.ActionEntry footerAction(String actionId) {
            SettingsTemplateModel.ListGroup<WeavingModelEntry> providers = providers();
            assertNotNull(providers, "the page has no provider list");
            for (SettingsTemplateModel.ActionEntry entry : providers.footerActions()) {
                if (entry.id().equals(actionId)) {
                    return entry;
                }
            }
            return fail("the provider list has no footer action " + actionId);
        }

        /** The language key the vector-model hint row currently shows. */
        private String embeddingHintKey() {
            SettingsTemplateModel.CompoundGroup embedding = group(EMBEDDING_GROUP);
            assertNotNull(embedding, "the vector model has a section of its own");
            for (SettingsTemplateModel.StatusEntry entry : embedding.statuses()) {
                if (entry.id().equals("llm.embedding.hint")) {
                    return entry.value().get().value();
                }
            }
            return fail("the vector model section has no hint row");
        }

        private String editorStatusValue(String rowId) {
            SettingsTemplateModel.CompoundGroup editor = editor();
            assertNotNull(editor, "no editor section to read");
            for (SettingsTemplateModel.StatusEntry entry : editor.statuses()) {
                if (entry.id().equals(rowId)) {
                    return entry.value().get().value();
                }
            }
            fail("the editor has no status row " + rowId);
            return "";
        }

        private void typeEditorText(String optionId, String value) {
            SettingsTemplateModel.CompoundGroup editor = editor();
            assertNotNull(editor, "no editor section to type into");
            for (SettingsTemplateModel.OptionEntry option : editor.options()) {
                if (option.id().equals(optionId) && option instanceof SettingsTemplateModel.TextEntry text) {
                    assertTrue(text.visible().getAsBoolean(), () -> optionId + " is hidden");
                    text.setter().accept(value);
                    return;
                }
            }
            fail("the editor has no text field " + optionId);
        }

        @SuppressWarnings("unchecked")
        private void setEditorSelect(String optionId, Object value) {
            SettingsTemplateModel.CompoundGroup editor = editor();
            assertNotNull(editor, "no editor section to select in");
            for (SettingsTemplateModel.OptionEntry option : editor.options()) {
                if (option.id().equals(optionId) && option instanceof SettingsTemplateModel.SelectEntry<?> select) {
                    assertTrue(select.visible().getAsBoolean(), () -> optionId + " is hidden");
                    ((SettingsTemplateModel.SelectEntry<Object>) select).setter().accept(value);
                    return;
                }
            }
            fail("the editor has no select " + optionId);
        }

        @Override
        public void close() {
            executors.close();
        }
    }

    /** The catalog seam as the page drives it: records what was asked and answers what a test set. */
    private static final class RecordingCatalogClient implements LlmModelCatalogClient {
        private final List<Request> requests = new ArrayList<>();
        private LlmModelCatalogResult answer = LlmModelCatalogResult.success(List.of("fetched-a", "fetched-b"));

        private void answer(LlmModelCatalogResult answer) {
            this.answer = answer;
        }

        private List<Request> requests() {
            return List.copyOf(requests);
        }

        @Override
        public void listModels(String baseUrl, String apiKey, LlmModelCatalogKeySource keySource,
                               java.util.function.Consumer<LlmModelCatalogResult> sink) {
            requests.add(new Request(baseUrl, apiKey, keySource));
            sink.accept(answer);
        }

        private record Request(String baseUrl, String apiKey, LlmModelCatalogKeySource keySource) {
        }
    }

    /**
     * The configuration port the page writes to. It only implements what the settings page touches, so a
     * test can assert what one save did to the profile.
     */
    private static final class FakeAccess implements WeavingSettingsAccess {
        private final Path basePath;
        private final Map<String, String> apiKeys = new LinkedHashMap<>();
        private final Map<String, LlmReasoningProfile> reasoningProfiles = new LinkedHashMap<>();
        private final Map<String, LlmWireCompat> wireCompat = new LinkedHashMap<>();
        private boolean enabled = true;
        private String customName = "";
        private List<WeavingModelEntry> models;
        private String activeModelId = WeavingModelEntry.LEGACY_ID;
        private int embeddingGpuLayers = WeavingConfiguration.EMBEDDING_GPU_LAYERS_ALL;
        private int saves;

        private FakeAccess(Path basePath) {
            this.basePath = basePath;
        }

        /** Presets the configured providers, as a player who configured some before opening the page has. */
        private void seedProviders(List<WeavingModelEntry> seeds) {
            this.models = List.copyOf(seeds);
            this.activeModelId = seeds.get(0).id();
        }

        private List<String> entryIds() {
            return getLlmModels().stream().map(WeavingModelEntry::id).toList();
        }

        @Override
        public boolean isLlmEnabled() {
            return enabled;
        }

        @Override
        public void setLlmEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        @Override
        public String getCustomLlmName() {
            return customName;
        }

        @Override
        public void setCustomLlmName(String name) {
            this.customName = name == null ? "" : name;
        }

        @Override
        public Path getLlmBasePath() {
            return basePath;
        }

        @Override
        public void setLlmRemoteBaseUrl(String baseUrl) {
        }

        @Override
        public void setLlmRemoteApiKey(String apiKey) {
        }

        @Override
        public void setLlmRemoteModel(String model) {
        }

        @Override
        public List<WeavingModelEntry> getLlmModels() {
            return models != null
                    ? models
                    : List.of(WeavingModelEntry.legacy(getLlmRemoteBaseUrl(), getLlmRemoteModel(),
                            getLlmContextWindowTokens()));
        }

        @Override
        public void setLlmModels(List<WeavingModelEntry> models) {
            this.models = models == null ? null : List.copyOf(models);
        }

        @Override
        public String getLlmActiveModelId() {
            return activeModelId;
        }

        @Override
        public void setLlmActiveModelId(String modelId) {
            this.activeModelId = modelId;
        }

        @Override
        public String getLlmApiKey(String modelId) {
            return apiKeys.getOrDefault(modelId, "");
        }

        @Override
        public void setLlmApiKey(String modelId, String apiKey) {
            if (apiKey == null || apiKey.isBlank()) {
                apiKeys.remove(modelId);
            } else {
                apiKeys.put(modelId, apiKey);
            }
        }

        @Override
        public LlmReasoningProfile getLlmReasoningProfile(String entryId) {
            return reasoningProfiles.get(entryId);
        }

        @Override
        public void setLlmReasoningProfile(String entryId, LlmReasoningProfile profile) {
            if (profile == null) {
                reasoningProfiles.remove(entryId);
            } else {
                reasoningProfiles.put(entryId, profile);
            }
        }

        @Override
        public LlmWireCompat getLlmWireCompat(String entryId) {
            return wireCompat.get(entryId);
        }

        @Override
        public void setLlmWireCompat(String entryId, LlmWireCompat compat) {
            if (compat == null) {
                wireCompat.remove(entryId);
            } else {
                wireCompat.put(entryId, compat);
            }
        }

        @Override
        public int getLlmEmbeddingGpuLayers() {
            return embeddingGpuLayers;
        }

        @Override
        public void setLlmEmbeddingGpuLayers(int layers) {
            this.embeddingGpuLayers = layers;
        }

        @Override
        public void save() {
            saves++;
        }

        private int saveCount() {
            return saves;
        }
    }

    /** Only the game directory is real; the page must not need anything else. */
    private record FakeGameEnvironment(Path gameDirectory) implements IGameEnvironment {
        @Override
        public void executeOnMainThread(Runnable task) {
            task.run();
        }

        @Override
        public Path getGameDirectory() {
            return gameDirectory;
        }

        @Override
        public boolean isClientSide() {
            return true;
        }

        @Override
        public void openFolder(Path dir) {
        }

        @Override
        public void info(String msg) {
        }

        @Override
        public void warn(String msg) {
        }

        @Override
        public void error(String msg, Throwable t) {
        }

        @Override
        public DiagnosticSink diagnostics() {
            return DiagnosticSink.NOOP;
        }
    }
}
