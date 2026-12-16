package com.rheinmetal.tianshu.lab;

import com.rheinmetal.tianshu.api.config.ModuleConfigStore;
import com.rheinmetal.tianshu.client.api.settings.ModuleSettingsContext;
import com.rheinmetal.tianshu.client.api.settings.ModuleSettingsPanel;
import com.rheinmetal.tianshu.client.api.settings.SettingsButtonStyle;
import com.rheinmetal.tianshu.client.api.settings.SettingsListCard;
import com.rheinmetal.tianshu.client.api.settings.TextBlockLevel;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElements;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerHost;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerModel;
import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.settings.model.ModuleSettingsCategory;
import com.rheinmetal.tianshu.client.settings.registry.TianshuSettingsRegistry;
import com.rheinmetal.tianshu.client.settings.registry.TianshuSettingsRegistrySource;
import com.rheinmetal.tianshu.client.settings.session.ModuleSettingsSessionBuilder;
import com.rheinmetal.tianshu.client.settings.session.MutableSettingsValue;

import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

record LabControlsSettingsSource(ModuleConfigStore store, SettingsLayerHost layers) implements TianshuSettingsRegistrySource {
    static final String CATEGORY = LabModule.MODULE_ID + ".controls";
    private static final List<String> SAMPLES = IntStream.rangeClosed(1, 32)
            .mapToObj(i -> String.format(Locale.ROOT, "S%02d", i)).toList();

    @Override
    public void contribute(TianshuSettingsRegistry registry, ModuleSettingsContext context) {
        Page page = new Page(store, layers);
        context.settingsSessions().registerOrReplace(new ModuleSettingsSessionBuilder(CATEGORY)
                .values(page.enabled, page.details, page.name, page.sample, page.weight)
                .persist(store::save).validationFailureMessage(label("required")).build());
        registry.registerCategory(ModuleSettingsCategory.builder(CATEGORY)
                .title(label("title")).description(label("description")).order(96).panel(page::build).build());
    }

    private static UiText label(String key, Object... args) {
        return UiText.key("tianshu.gui.lab.controls." + key, args);
    }

    private static final class Page {
        private final SettingsLayerHost layers;
        private final MutableSettingsValue<Boolean> enabled;
        private final MutableSettingsValue<Boolean> details;
        private final MutableSettingsValue<String> name;
        private final MutableSettingsValue<String> sample;
        private final MutableSettingsValue<Double> weight;
        private int limit = SAMPLES.size();
        private int parentClicks;
        private int closedLayers;

        Page(ModuleConfigStore store, SettingsLayerHost layers) {
            this.layers = layers;
            enabled = new MutableSettingsValue<>(() -> store.getBoolean("controls.enabled", true),
                    value -> store.setBoolean("controls.enabled", value));
            details = new MutableSettingsValue<>(() -> store.getBoolean("controls.details", true),
                    value -> store.setBoolean("controls.details", value));
            name = new MutableSettingsValue<>(() -> store.getString("controls.name", SAMPLES.get(0)),
                    value -> store.setString("controls.name", value), value -> !value.isBlank());
            sample = new MutableSettingsValue<>(() -> store.getString("controls.sample", SAMPLES.get(0)),
                    value -> store.setString("controls.sample", value));
            weight = new MutableSettingsValue<>(() -> store.getDouble("controls.weight", 0.5),
                    value -> store.setDouble("controls.weight", value));
        }

        void build(ModuleSettingsPanel panel, ModuleSettingsContext context) {
            panel.actions("editor", label("editor"), actions -> actions
                            .button("open", label("open"), SettingsButtonStyle.PRIMARY, () -> open(sample.get()), () -> true)
                            .button("click", label("click"), () -> parentClicks++, () -> true)
                            .button("reset", label("reset"), SettingsButtonStyle.DANGER,
                                    () -> context.settingsCoordinator().reset(CATEGORY),
                                    () -> context.settingsCoordinator().canReset(CATEGORY)))
                    .status("counters", label("observed"), rows -> rows
                            .row("clicks", label("clicks"), () -> UiText.literal(Integer.toString(parentClicks)))
                            .row("closed", label("closed"), () -> UiText.literal(Integer.toString(closedLayers)))
                            .row("sample", label("selection"), () -> UiText.literal(sample.get())))
                    .enable("enable", label("enable"), enabled)
                    .columns("columns", 1, 1, columns -> columns
                            .column(0, left -> left.options("fields", label("fields"), enabled::get, options -> options
                                    .text("name", label("name"), name)
                                    .slider("weight", label("weight"), weight, 0, 1)))
                            .column(1, right -> right.toggles("display", label("display"), toggles -> toggles
                                    .toggle("details", label("details"), details))))
                    .text("guide", label("guide"), TextBlockLevel.INFO)
                    .text("disabled", label("disabled"), TextBlockLevel.WARNING, () -> true, () -> !enabled.get())
                    .text("invalid", label("required"), TextBlockLevel.ERROR, () -> true, () -> !name.valid())
                    .separator("samples")
                    .<String>list("shortcuts", label("shortcuts"), list -> list
                            .items(() -> List.of(SAMPLES.get(0), SAMPLES.get(15), SAMPLES.get(SAMPLES.size() - 1)))
                            .label(UiText::literal).selected(sample::get).onSelect(sample::set)
                            .footerActions(actions -> actions.button("edit_selected", label("open"),
                                    () -> open(sample.get()), () -> true)))
                    .<String>catalog("catalog", label("catalog"), options -> options
                                    .select("limit", label("limit"), List.of(0, 8, SAMPLES.size()), () -> limit,
                                            count -> UiText.literal(count.toString()), count -> limit = count),
                            list -> list.items(() -> SAMPLES.subList(0, limit)).card(this::card)
                                    .selected(sample::get).onSelect(sample::set).emptyText(label("empty"))
                                    .itemActions((id, actions) -> actions.button("edit", label("edit"), this::open)))
                    .compound("keyboard", label("keyboard"), options -> options
                                    .keyBinding("chat_key", label("chat_key"), "key.tianshu.text_input"),
                            actions -> actions.button("click_again", label("click"), () -> parentClicks++, () -> true),
                            rows -> rows.row("click_total", label("clicks"), () -> UiText.literal(Integer.toString(parentClicks))));
        }

        private SettingsListCard card(String id) {
            return new SettingsListCard(UiText.literal(id), id.equals(sample.get()) ? label("selected") : null,
                    details.get() ? List.of(label("card_detail", id)) : List.of(),
                    details.get() ? List.of(label("badge")) : List.of());
        }

        private void open(String initialSample) {
            layers.open(new Editor(initialSample).model());
        }

        // One edit buffer per modal. Closing can record a visit, but only Apply changes the page draft.
        private final class Editor {
            private String editedName = name.get();
            private String selected;
            private String search = "";

            Editor(String initialSample) {
                selected = initialSample;
            }

            SettingsLayerModel model() {
                return SettingsLayerModel.of(label("editor"),
                        SettingsLayerElements.text("name", label("name"), label("required"),
                                () -> editedName, value -> editedName = value),
                        SettingsLayerElements.searchableList("samples", label("catalog"), label("empty"),
                                () -> SAMPLES, () -> selected, value -> selected = value,
                                label("search"), () -> search, value -> search = value),
                        SettingsLayerElements.status("selection", () -> label("preview", selected)),
                        SettingsLayerElements.status("clicks", () -> label("behind", parentClicks)),
                        SettingsLayerElements.actions("buttons",
                                SettingsLayerElements.action("cancel", label("cancel"), SettingsButtonStyle.NORMAL,
                                        () -> true, () -> {}, true),
                                SettingsLayerElements.action("apply", label("apply"), SettingsButtonStyle.PRIMARY,
                                        () -> !editedName.isBlank(), () -> {
                                            name.set(editedName);
                                            sample.set(selected);
                                        }, true)))
                        .closedBy(() -> closedLayers++);
            }
        }
    }
}
