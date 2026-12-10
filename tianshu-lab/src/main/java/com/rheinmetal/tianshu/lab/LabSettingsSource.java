package com.rheinmetal.tianshu.lab;

import com.rheinmetal.tianshu.client.api.settings.ModuleSettingsContext;
import com.rheinmetal.tianshu.client.api.settings.ModuleSettingsPanel;
import com.rheinmetal.tianshu.client.api.settings.SettingsButtonStyle;
import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.settings.model.ModuleSettingsCategory;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink;
import com.rheinmetal.tianshu.client.settings.registry.TianshuSettingsRegistry;
import com.rheinmetal.tianshu.client.settings.registry.TianshuSettingsRegistrySource;
import com.rheinmetal.tianshu.client.settings.session.SettingsSaveResult;
import com.rheinmetal.tianshu.client.settings.session.SettingsValidationResult;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueHoldTier;

import com.rheinmetal.tianshu.lab.acceptance.AcceptanceContext;
import com.rheinmetal.tianshu.lab.acceptance.PresenceAcceptanceCase;

import java.util.List;
import java.util.Locale;

/**
 * The bench's page: choose what each participant looks for, register them, and keep or release the session
 * by hand.
 *
 * <p>Hidden while the debug switch is off. That is not cosmetic: without the switch the module does not
 * register its participants either, so showing controls that cannot work would be a lie about the
 * session.</p>
 */
public final class LabSettingsSource implements TianshuSettingsRegistrySource {
    private final LabModuleControl module;
    private final LabToolConsole tools;
    private final LabCapabilityCheck capabilities;
    private final LabAcceptance acceptance;

    public LabSettingsSource(LabModuleControl module, DiagnosticSink diagnostics) {
        this.module = module;
        this.tools = new LabToolConsole(diagnostics);
        this.capabilities = new LabCapabilityCheck(diagnostics);
        this.acceptance = new LabAcceptance(diagnostics);
    }

    @Override
    public void contribute(TianshuSettingsRegistry registry, ModuleSettingsContext context) {
        if (registry == null || context == null || module == null) {
            return;
        }
        context.settingsSessions().registerOrReplace(new Session());
        registry.registerCategory(ModuleSettingsCategory.builder(LabModule.MODULE_ID)
                .title(lab("title"))
                .description(lab("description"))
                .order(95)
                .panel(this::buildPanel)
                .build());
    }

    private void buildPanel(ModuleSettingsPanel panel, ModuleSettingsContext context) {
        panel.options("lab.participants", lab("section.participants"), module::debugEnabled, module::debugEnabled, options -> options
                        .text("lab.crosshair", lab("option.crosshair"), module::crosshairFilter, module::setCrosshairFilter, module::debugEnabled)
                        .text("lab.held", lab("option.held"), module::heldItemId, module::setHeldItemId, module::debugEnabled)
                        .text("lab.wake", lab("option.wake"), module::wakeWords, module::setWakeWords, module::debugEnabled)
                        .select("lab.hold_tier", lab("option.hold_tier"), List.of(DialogueHoldTier.values()),
                                module::holdTier, LabSettingsSource::holdTierLabel, module::setHoldTier, module::debugEnabled))
                .toggles("lab.behaviour", lab("section.behaviour"), module::debugEnabled, module::debugEnabled, group -> group
                        .toggle("lab.reply_demo", lab("action.reply_demo"), PresenceAcceptanceCase::replyDemoEnabled,
                                PresenceAcceptanceCase::setReplyDemoEnabled, PresenceAcceptanceCase::available)
                        .toggle("lab.auto_release", lab("option.auto_release"),
                                module::autoRelease, module::setAutoRelease, module::debugEnabled))
                .options("lab.tool", lab("section.tool"), module::debugEnabled, module::debugEnabled, options -> options
                        .select("lab.tool.caller", lab("option.tool_caller"), List.of(LabToolConsole.Caller.values()),
                                tools::caller, caller -> lab("tool_caller." + caller.name().toLowerCase(Locale.ROOT)),
                                tools::setCaller, module::debugEnabled)
                        .text("lab.tool.id", lab("option.tool_id"), tools::toolId, tools::setToolId, module::debugEnabled)
                        .text("lab.tool.args", lab("option.tool_args"), tools::argsJson, tools::setArgsJson, module::debugEnabled))
                .options("lab.acceptance.options", lab("section.acceptance"), module::debugEnabled, module::debugEnabled, options -> options
                        .select("lab.acceptance.suite", lab("option.acceptance_suite"),
                                List.of(AcceptanceContext.SUITE_ALL, AcceptanceContext.SUITE_WEAVING,
                                        AcceptanceContext.SUITE_WEAVING_FULL, AcceptanceContext.SUITE_ECHO),
                                acceptance::selectedSuite,
                                value -> lab("suite." + value.replace('-', '_')),
                                acceptance::setSuite, module::debugEnabled))
                .actions("lab.actions", lab("section.actions"), module::debugEnabled, module::debugEnabled, actions -> actions
                        .button("lab.register", lab("action.register"), SettingsButtonStyle.PRIMARY,
                                module::registerParticipants, () -> true)
                        .button("lab.unregister", lab("action.unregister"), SettingsButtonStyle.DANGER,
                                module::unregisterParticipants, module::participantsRegistered)
                        .button("lab.release", lab("action.release"), module::releaseCurrentSession, module::sessionHeld)
                        .button("lab.extend", lab("action.extend"), module::extendCurrentSession, module::sessionHeld)
                        .button("lab.tool.run", lab("action.run_tool"), SettingsButtonStyle.PRIMARY,
                                tools::run, () -> true)
                        .button("lab.capabilities", lab("action.capabilities"), SettingsButtonStyle.PRIMARY,
                                () -> {
                                    Thread worker = new Thread(capabilities::run, "tianshu-lab-check");
                                    worker.setDaemon(true);
                                    worker.start();
                                }, () -> true)
                        .button("lab.reply_bubbles", lab("action.reply_bubbles"), () -> {
                            Thread worker = new Thread(acceptance::runReplies, "tianshu-lab-reply-bubbles");
                            worker.setDaemon(true);
                            worker.start();
                        }, () -> true)
                        .button("lab.acceptance", lab("action.acceptance"), SettingsButtonStyle.PRIMARY,
                                () -> {
                                    Thread worker = new Thread(acceptance::run, "tianshu-lab-acceptance");
                                    worker.setDaemon(true);
                                    worker.start();
                                }, () -> true))
                .status("lab.status", lab("section.status"), module::debugEnabled, module::debugEnabled, status -> status
                        .row("lab.status.participants", lab("row.participants"), () -> {
                            String ids = module.registeredParticipants();
                            return ids.isBlank() ? common("off") : UiText.literal(ids);
                        })
                        .row("lab.status.session", lab("row.session"), () -> module.sessionHeld()
                                ? UiText.literal(module.status().sessionId()) : common("dash"))
                        .row("lab.status.owner", lab("row.owner"), () -> module.sessionHeld()
                                ? UiText.literal(module.status().ownerParticipantId()) : common("dash"))
                        .row("lab.status.delivery", lab("row.delivery"), () -> {
                            String text = module.status().lastDeliveryText();
                            return text.isBlank() ? common("dash") : UiText.literal(text);
                        })
                        .row("lab.status.error", lab("row.error"), () -> {
                            String error = module.status().lastError();
                            return error.isBlank() ? common("dash") : UiText.literal(error);
                        })
                        .row("lab.status.tool", lab("row.tool"), () -> {
                            UiText text = tools.displayResult();
                            return text.isBlank() ? common("dash") : text;
                        })
                        .row("lab.status.capabilities", lab("row.capabilities"), () -> {
                            String text = capabilities.report();
                            return text.isBlank() ? common("dash") : UiText.literal(text);
                        })
                        .row("lab.status.acceptance", lab("row.acceptance"), () -> {
                            String text = acceptance.report();
                            return text.isBlank() ? common("dash") : UiText.literal(text);
                        }));
    }

    private static UiText lab(String key, Object... args) {
        return UiText.key("tianshu.gui.lab." + key, args);
    }

    private static UiText holdTierLabel(DialogueHoldTier tier) {
        return lab("hold_tier." + tier.name().toLowerCase(Locale.ROOT));
    }

    private static UiText common(String key, Object... args) {
        return UiText.key("tianshu.gui.common." + key, args);
    }

    /**
     * The bench persists nothing: every control is a live test action, so the page never reports unsaved
     * changes and its save button is a no-op.
     */
    private final class Session implements com.rheinmetal.tianshu.client.settings.session.ModuleSettingsSession {
        @Override
        public String moduleId() {
            return LabModule.MODULE_ID;
        }

        @Override
        public boolean dirty() {
            return false;
        }

        @Override
        public SettingsValidationResult validate() {
            return SettingsValidationResult.successful();
        }

        @Override
        public SettingsSaveResult save() {
            return SettingsSaveResult.success(lab("message.saved"), false, false, false);
        }

        @Override
        public void reset() {
        }
    }
}