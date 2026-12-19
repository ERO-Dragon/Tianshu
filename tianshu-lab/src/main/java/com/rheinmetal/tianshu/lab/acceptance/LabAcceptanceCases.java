package com.rheinmetal.tianshu.lab.acceptance;

import com.rheinmetal.tianshu.api.entity.BodyToolException;
import com.rheinmetal.tianshu.api.capability.CapabilitySharing;
import com.rheinmetal.tianshu.lab.LabModuleRegistration;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.agent.AgentSession;
import com.rheinmetal.tianshu.api.capability.CapabilityBinding;
import com.rheinmetal.tianshu.api.capability.CapabilityCatalog;
import com.rheinmetal.tianshu.api.capability.CapabilityDescriptor;
import com.rheinmetal.tianshu.api.capability.CapabilityExposure;
import com.rheinmetal.tianshu.api.capability.CapabilityId;
import com.rheinmetal.tianshu.api.capability.CapabilityKind;
import com.rheinmetal.tianshu.api.capability.WorkflowDeclaration;
import com.rheinmetal.tianshu.api.capability.WorkflowExecutor;
import com.rheinmetal.tianshu.api.capability.WorkflowStep;
import com.rheinmetal.tianshu.api.capability.WorkflowValue;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticPrivacy;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSeverity;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.capability.skill.SkillReferences;
import com.rheinmetal.tianshu.api.tool.BodyAutonomy;
import com.rheinmetal.tianshu.api.tool.ServerBodyAutonomyCeiling;
import com.rheinmetal.tianshu.api.tool.ToolAutonomy;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.StopRequestStatus;
import com.rheinmetal.tianshu.api.tool.ToolCallHandle;import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolPermission;
import com.rheinmetal.tianshu.api.tool.ToolPolicy;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.api.tool.ToolSpec;

import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.entity.ActionWaits;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.game.ActorStatus;
import com.rheinmetal.tianshu.api.game.ActorStatusPort;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.MoveOptions;
import com.rheinmetal.tianshu.api.entity.MoveResult;
import com.rheinmetal.tianshu.api.entity.BodyController;
import com.rheinmetal.tianshu.api.entity.BodyFailure;
import com.rheinmetal.tianshu.api.entity.EntityActor;
import java.util.Optional;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntitySpawnPort;
import com.rheinmetal.tianshu.api.assembly.InstalledMods;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.client.host.game.ClientGameContextPort;
import com.rheinmetal.tianshu.client.host.game.GamePlayerPose;
import com.rheinmetal.tianshu.client.host.game.GameInventoryEntry;
import com.rheinmetal.tianshu.model.ModelDownloadHttpClient;
import com.rheinmetal.tianshu.protocol.runtime.ModuleRuntimeAccess;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolCapabilityRegistration;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolTaskSpec;
import com.rheinmetal.tianshu.lab.LabHostTrace;
import com.rheinmetal.tianshu.lab.LabModule;
import com.rheinmetal.tianshu.lab.LabProtocolAdapter;
import com.rheinmetal.tianshu.client.settings.session.ModuleSettingsSessionBuilder;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * The bench's acceptance suite: the properties of the platform that can be checked from inside the running client,
 * without a second player, a dedicated server, or an ear.
 *
 * <p>Every case is reversible. The ones that need a switched-off tool or a probe capability put the table back the
 * way they found it in a {@code finally}, because an acceptance run that leaves the session altered makes the next
 * manual check a lie about the state it is checking.</p>
 *
 * <p>What is <em>not</em> here is listed by {@link AcceptanceReport#uncovered()} with the reason and the place that
 * does cover it. Adding a case that pretends to check one of those would be worse than the gap.</p>
 */
public final class LabAcceptanceCases {

    private static final ToolId READ_TOOL = ToolId.of("minecraft", "capability.read");
    private static final CapabilityId READ_CAPABILITY = CapabilityId.parse(READ_TOOL.toString());
    private static final ToolId FULL_PROBE = ToolId.of("lab", "acceptance-full");
    private static final CapabilityId SKILL_PROBE = CapabilityId.of("lab", "acceptance-skill");
    private static final ToolId SESSION_PROBE = ToolId.of("lab", "acceptance-session");
    private static final ToolId STRICT_PROBE = ToolId.of("lab", "acceptance-strict");
    private static final CapabilityId SESSION_SKILL_PROBE = CapabilityId.of("lab", "acceptance-session-skill");
    private static final CapabilityId HANG_PROBE = CapabilityId.of("lab", "acceptance-hang");
    private static final CapabilityId LONG_PROBE = CapabilityId.of("lab", "acceptance-long");
    private static final CapabilityId FAILING_PROBE = CapabilityId.of("lab", "acceptance-failing");
    private static final String ENABLED = "enabled";
    private static final String CODE = "code";
    private static final String MESSAGE = "message";
    private static final long CALL_TIMEOUT_SECONDS = 5L;
    /** The type this bench declares in {@code META-INF/tianshu/body_types.json}; the namespace is the module's. */
    private static final String DECLARED_BODY_TYPE = LabModuleRegistration.MOD_ID + ":acceptance_orb";
    /** A second declared type; only its hit points differ, so a case can tell declaration from default. */
    private static final String DECLARED_HEAVY_TYPE = LabModuleRegistration.MOD_ID + ":acceptance_heavy";

    private LabAcceptanceCases() {
    }

    static List<AcceptanceCase> all(InstalledMods installed) {
        List<AcceptanceCase> cases = new ArrayList<>();
        cases.add(twoViewsAgree());
        cases.add(disabledToolStaysVisible());
        cases.add(fullTierIsHiddenFromAConservativeCaller());
        cases.add(serverToolsHiddenWhileNotConnected());
        cases.add(unknownFieldIsRejectedWithItsPath());
        cases.add(unknownCapabilityAndToolIdDiffer());
        cases.add(publishedSchemasDeclareStrictness());
        cases.add(theContractNamesEveryToolTheSessionLists());
        cases.add(anOlderSnapshotKeepsItsOwnRows());
        cases.add(theReadToolListsWithoutAnId());
        cases.add(aThrowingChangeListenerDoesNotStarveTheOthers());
        cases.add(anUnknownCapabilityIsAnEnvelopeNotAnException());
        cases.add(aFailingHandlerBecomesAFailedEnvelope());
        cases.add(toolIdsRoundTripThroughTheSharedGrammar());
        cases.add(everyToolRowIsUsableByAConsumer());
        cases.add(flippingAToolReachesTheListeners());
        cases.add(higherTiersOnlyEverAddTools());
        cases.add(twoReadsOfTheTableAgree());
        cases.add(aNullAttributeValueIsNormalized());
        cases.add(everyCapabilityKindResolves());
        cases.add(aDuplicateRegistrationIsRefused());
        cases.add(aFailedEnvelopeHasNoText());
        cases.add(anEventWithoutSeverityIsRefused());
        cases.add(everyBodyToolIsReachableAndAnswers());
        cases.add(aModuleTaskRunsAndItsLaneSurvivesAFailure());
        cases.add(theHostAssemblesAnOutsideModuleOnce());
        cases.add(aModuleReachesItsOwnCapabilityThroughTheCentre());
        cases.add(aSecondDeclarationOfOneCapabilityIsRefused());
        cases.add(aTopicReachesEverySubscriber());
        cases.add(aBodyCoordinateOutsideTheWorldIsRefused());
        cases.add(aBodyThatFailsVerificationIsNeverPromoted());
        cases.add(aCorruptBodyIsRetriedBeforeTheInstallFails());
        cases.add(theGameContextDescribesALoadedWorld());
        cases.add(theGameContextCapturesDoNotThrow());
        cases.add(aPlayerCommandsTheBodyItOwns());
        cases.add(anotherModuleCannotDriveABodyItDoesNotOwn());
        cases.add(aModuleSpawnsAndReleasesTheTypeItDeclared());
        cases.add(aDeclaredBodyStartsWithItsDeclaredHealth());
        cases.add(aHumanBodyWalksToADestination());
        cases.add(aModuleDrivesTheBodyTypeItDeclared());
        cases.add(breakingABlockLeavesAReceipt());
        cases.add(anEmptyPickupExplainsItself());
        cases.add(aRefusedWalkKeepsItsReceipt());
        cases.add(twoSubjectsPerceiveDifferentTargets());
        cases.add(boundedScansReportTheirCost());
        cases.add(aTreeBecomesPlanks());
        cases.add(aLongWalkCanBeStopped());
        cases.add(aTaskCanBeStartedAndCollected());
        cases.add(aStolenTargetFailsClearly());
        cases.add(aBodyRefusesAnUnregisteredBody());
        cases.add(theAdapterTakesTheBodyTypeDeclarationsAtStartup());
        cases.add(anActionReachesTheServerAndComesBackExecuted());
        cases.add(anActionIsRefusedByTheServerSwitchWhenItsOff());
        cases.add(anActionWithBadArgumentsIsRefusedByTheServerSideValidation());
        cases.add(everyToolAnswersAnEnvelope());
        cases.add(ToolExercises.everyToolDoesItsJob());
        cases.add(bodyMiningDropsFollowTheHeldTool());
        cases.add(eachActionAnswersToItsOwnSwitch());
        cases.add(aBodyComesBackAfterTheWorldReloads());
        cases.add(aBodyCreatedOnTheServerIsVisibleToTheClient());
        cases.add(theQueryToolsAnswerARealId());
        cases.add(aPlayerAndABodyReadTheSameBlock());
        cases.add(theSessionDescribesItself());
        cases.add(anItemCanBeReadBySlot());
        cases.add(theBodyReadsAnswerForAnOwnedBody());
        cases.add(aCarrierOwnBagAnswersBothHalves());
        cases.add(theClientListsItsPacksAndSounds());
        cases.add(severalBodiesAtOnceAreAllReachable());
        cases.add(anAgentInAPlayersSessionDrivesABody());
        cases.add(everyServerActionAnswersForItself());
        cases.add(theOpenContainerComesBackAsAValue());
        cases.add(handingItemsOverNeedsAReceiver());
        cases.add(aPlacementLineNeedsAKnownDirection());
        cases.add(registeringMovesTheRevisionAndNotifies());
        cases.add(sessionComposesDiscoveryCallAndRead());
        cases.add(sessionDescribesItsContract());
        cases.add(sessionStopsNotifyingAfterUnsubscribe());
        cases.add(aCapabilityThatHangsIsCutOffByTheBudget());
        cases.add(theReadToolPassesThePageToTheProvider());
        cases.add(diagnosticEventsValidateTheirIdentity());
        cases.add(aSettingsSessionMustDeclareWhereItPersists());
        // Dialogue turns through Intake's injected path: repair evidence and arbitration ownership. Kept in its own
        // file because these cases talk to another module's topics and participants.
        if (installed.isLoaded("tianshu_intake")) {
            cases.addAll(DialogueAcceptanceCases.all());
        } else {
            // The rows below reach into the intake classes by name; registering them without the jar turns a
            // composition that simply lacks that module into a dozen NoClassDefFoundError failures.
            cases.add(AcceptanceCase.of("DLG-ENV-01", "the dialogue acceptance rows need the intake jar",
                    () -> AcceptanceOutcome.skip("DLG-ENV-01", "the dialogue acceptance rows need the intake jar",
                            "tianshu_intake is not installed on this side")));
        }
        cases.addAll(List.of(PresenceAcceptanceCase.values()));
        if (installed.isLoaded("tianshu_weaving")) {
            cases.addAll(WeavingAcceptanceCases.all());
        } else {
            cases.add(AcceptanceCase.of("W-ENV-01", "the weaving acceptance rows need the weaving jar",
                    () -> AcceptanceOutcome.skip("W-ENV-01", "the weaving acceptance rows need the weaving jar",
                            "tianshu_weaving is not installed on this side")));
        }
        if (installed.isLoaded("tianshu_echo")) {
            cases.addAll(EchoAcceptanceCases.all());
        } else {
            cases.add(AcceptanceCase.of("E-ENV-01", "the echo acceptance rows need the echo jar",
                    () -> AcceptanceOutcome.skip("E-ENV-01", "the echo acceptance rows need the echo jar",
                            "tianshu_echo is not installed on this side")));
        }
        cases.add(deliberateFailure());
        return List.copyOf(cases);
    }

    /**
     * The catalogue the agent reads and the table a consumer renders must name the same tools.
     *
     * <p>They are two views of one table, filtered by the same permission/side/autonomy rules in two places. When
     * they drift, a model is told a capability exists and then refused it. This is the failure mode recorded as the MCP
     * dead-gate.</p>
     */
    private static AcceptanceCase twoViewsAgree() {
        final String id = "ACC-EXP-1";
        final String title = "the tool catalogue and the capability table list the same tools";
        return AcceptanceCase.of(id, title, () -> {
            ToolCaller caller = ToolCaller.player("lab", true);
            Set<String> catalogue = new TreeSet<>();
            for (ToolSpec spec : TianshuTools.catalog(caller, ToolSide.CLIENT)) {
                catalogue.add(spec.id().toString());
            }
            Set<String> exposed = new TreeSet<>();
            for (CapabilityDescriptor descriptor : CapabilityExposure.exposed(caller, ToolSide.CLIENT)) {
                // A workflow is called exactly like an atomic tool, so it is in the tool catalogue too. Comparing
                // against TOOL rows alone reports a published workflow as a drift the moment a module installs one.
                if (descriptor.kind().equals(CapabilityKind.TOOL)
                        || descriptor.kind().equals(CapabilityKind.WORKFLOW)) {
                    exposed.add(descriptor.id().toString());
                }
            }
            if (catalogue.isEmpty()) {
                return AcceptanceOutcome.skip(id, title,
                        "no tool is registered yet; two empty views would agree for the wrong reason");
            }
            if (catalogue.equals(exposed)) {
                return AcceptanceOutcome.pass(id, title, catalogue.size() + " tools, both views agree");
            }
            Set<String> onlyCatalogue = new TreeSet<>(catalogue);
            onlyCatalogue.removeAll(exposed);
            Set<String> onlyTable = new TreeSet<>(exposed);
            onlyTable.removeAll(catalogue);
            return AcceptanceOutcome.fail(id, title,
                    "only in the tool catalogue: " + onlyCatalogue + "; only in the capability table: " + onlyTable);
        });
    }

    /**
     * A switched-off tool stays discoverable and refuses the call with {@code DISABLED}.
     *
     * <p>Both halves matter: hiding it makes a model claim the capability does not exist, and reporting it but
     * executing it anyway would be worse. The switch is restored whether the case passes or not.</p>
     */
    private static AcceptanceCase disabledToolStaysVisible() {
        final String id = "ACC-EXP-2";
        final String title = "a switched-off tool stays listed as disabled and its call reports DISABLED";
        return AcceptanceCase.of(id, title, () -> {
            ToolCaller caller = ToolCaller.player("lab", true);
            TianshuTools.setEnabled(READ_TOOL, false);
            try {
                boolean listedInCatalogue = false;
                for (ToolSpec spec : TianshuTools.catalog(caller, ToolSide.CLIENT)) {
                    if (spec.id().equals(READ_TOOL) && !spec.enabled()) {
                        listedInCatalogue = true;
                    }
                }
                boolean listedInTable = false;
                for (CapabilityDescriptor descriptor : CapabilityExposure.exposed(caller, ToolSide.CLIENT)) {
                    if (!descriptor.id().equals(READ_CAPABILITY)) {
                        continue;
                    }
                    JsonElement enabled = descriptor.attributes().get(ENABLED);
                    listedInTable = enabled != null && enabled.isJsonPrimitive() && !enabled.getAsBoolean();
                }
                JsonObject args = new JsonObject();
                args.addProperty("id", "tianshu:game-basics");
                String code = codeOf(call(READ_TOOL, args, caller));
                if (listedInCatalogue && listedInTable && "DISABLED".equals(code)) {
                    return AcceptanceOutcome.pass(id, title,
                            "listed with enabled=false in both views; the call returned DISABLED");
                }
                return AcceptanceOutcome.fail(id, title, "catalogue=" + listedInCatalogue
                        + " table=" + listedInTable + " call=" + code);
            } finally {
                TianshuTools.clearEnabledOverride(READ_TOOL);
            }
        });
    }

    /**
     * A tool that declares the FULL tier must not reach a caller whose tier is conservative.
     *
     * <p>This is the whole point of the tier: a module can ask for the survival tier and the platform has to honour
     * it without that module doing its own filtering. The probe tool exists only for the duration of the case.</p>
     */
    private static AcceptanceCase fullTierIsHiddenFromAConservativeCaller() {
        final String id = "ACC-EXP-3";
        final String title = "a FULL-tier tool is invisible to a conservative caller and visible to a FULL one";
        return AcceptanceCase.of(id, title, () -> {
            TianshuTools.register(new FullProbeTool(), LabModuleRegistration.MOD_ID, CapabilitySharing.NONE);
            try {
                ToolCaller conservative = ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.CONSERVATIVE);
                ToolCaller full = ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL);
                boolean hidden = !lists(conservative, FULL_PROBE);
                boolean shown = lists(full, FULL_PROBE);
                if (hidden && shown) {
                    return AcceptanceOutcome.pass(id, title,
                            "conservative caller: absent; FULL caller: present");
                }
                return AcceptanceOutcome.fail(id, title,
                        "conservative caller saw it: " + !hidden + "; FULL caller saw it: " + shown);
            } finally {
                TianshuTools.unregister(FULL_PROBE);
            }
        });
    }

    /**
     * Server-side rows reach a client caller exactly when the server channel is available.
     *
     * <p>Written as an equivalence rather than "absent while disconnected", because a development client has the
     * channel up from the first tick: the earlier shape could only ever skip here, which is a permanent green light
     * that produces no information. When no server row exists on this side at all, the case still skips — but now
     * that is a statement about the table, not about a state nobody can reach.</p>
     */
    private static AcceptanceCase serverToolsHiddenWhileNotConnected() {
        final String id = "ACC-EXP-4";
        final String title = "server rows reach a client caller exactly when the server channel is available";
        return AcceptanceCase.of(id, title, () -> {
            boolean available = TianshuTools.serverAvailable();
            boolean anyServerRow = CapabilityCatalog.snapshot().descriptors().stream()
                    .anyMatch(descriptor -> descriptor.side() == ToolSide.SERVER);
            if (!anyServerRow) {
                return AcceptanceOutcome.skip(id, title,
                        "no server-side capability is registered on this side, so the filter has nothing to decide");
            }
            ToolCaller caller = ToolCaller.player("lab", true);
            int exposedServerRows = 0;
            for (CapabilityDescriptor descriptor : CapabilityExposure.exposed(caller, ToolSide.CLIENT)) {
                if (descriptor.side() == ToolSide.SERVER) {
                    exposedServerRows++;
                }
            }
            boolean consistent = available == (exposedServerRows > 0);
            if (consistent) {
                return AcceptanceOutcome.pass(id, title, "channel available=" + available
                        + ", server rows offered=" + exposedServerRows);
            }
            return AcceptanceOutcome.fail(id, title, "channel available=" + available
                    + " but server rows offered=" + exposedServerRows);
        });
    }

    /**
     * The validator honours a schema that declares its strictness.
     *
     * <p>Scoped to a probe tool on purpose. A sweep over every registered tool would have to send junk arguments to
     * write tools, and the platform's actual rule is "the schema decides": tools that do not declare
     * {@code additionalProperties: false} tolerate extra fields, which is a policy question recorded as an open
     * finding rather than a case that fails every run.</p>
     */
    private static AcceptanceCase unknownFieldIsRejectedWithItsPath() {
        final String id = "ACC-ARG-1";
        final String title = "a strict schema makes the validator refuse an undeclared field and name it";
        return AcceptanceCase.of(id, title, () -> {
            TianshuTools.register(new StrictProbeTool(), LabModuleRegistration.MOD_ID, CapabilitySharing.NONE);
            try {
                JsonObject args = new JsonObject();
                args.addProperty("value", "kept");
                args.addProperty("bogus", true);
                JsonObject envelope = call(STRICT_PROBE, args, ToolCaller.player("lab", true));
                String code = codeOf(envelope);
                String message = messageOf(envelope);
                if ("INVALID_ARGS".equals(code) && message.contains("bogus")) {
                    return AcceptanceOutcome.pass(id, title, "INVALID_ARGS naming bogus");
                }
                return AcceptanceOutcome.fail(id, title, "code=" + code + " message=" + message);
            } finally {
                TianshuTools.unregister(STRICT_PROBE);
            }
        });
    }

    /**
     * Two rejections that must stay distinct: an id nobody registered, and a tool id handed to the reader.
     *
     * <p>Collapsing them into one code costs the model the difference between "this does not exist, stop asking" and
     * "you used the wrong door".</p>
     */
    private static AcceptanceCase unknownCapabilityAndToolIdDiffer() {
        final String id = "ACC-ARG-2";
        final String title = "an unknown capability and a tool id are refused with different codes";
        return AcceptanceCase.of(id, title, () -> {
            ToolCaller caller = ToolCaller.player("lab", true);
            JsonObject unknownArgs = new JsonObject();
            unknownArgs.addProperty("id", "tianshu:there-is-no-such-capability");
            JsonObject toolArgs = new JsonObject();
            toolArgs.addProperty("id", READ_TOOL.toString());
            String unknown = codeOf(call(READ_TOOL, unknownArgs, caller));
            String tool = codeOf(call(READ_TOOL, toolArgs, caller));
            if ("UNKNOWN_TOOL".equals(unknown) && "INVALID_ARGS".equals(tool)) {
                return AcceptanceOutcome.pass(id, title, "unknown id -> UNKNOWN_TOOL; tool id -> INVALID_ARGS");
            }
            return AcceptanceOutcome.fail(id, title,
                    "unknown id -> " + unknown + "; tool id -> " + tool);
        });
    }

    /**
     * Registering and removing a capability moves the revision and reaches in-process listeners.
     *
     * <p>The revision is what lets a consumer decide to refresh; a table that changes without moving it makes every
     * cached view silently stale. The probe capability is removed in the same case, so the run leaves nothing.</p>
     */
    private static AcceptanceCase registeringMovesTheRevisionAndNotifies() {
        final String id = "ACC-CAT-1";
        final String title = "registering and removing a capability moves the revision and notifies listeners";
        return AcceptanceCase.of(id, title, () -> {
            CapabilityCatalog.unregister(SKILL_PROBE);
            long before = CapabilityCatalog.revision();
            List<String> seen = new CopyOnWriteArrayList<>();
            Runnable unsubscribe = CapabilityCatalog.subscribe(change -> {
                if (SKILL_PROBE.equals(change.descriptor().id())) {
                    seen.add(change.action().name());
                }
            });
            try {
                CapabilityCatalog.register(new CapabilityDescriptor(
                                SKILL_PROBE, CapabilityKind.SKILL, CapabilityBinding.LOCAL,
                                "Registered by the lab acceptance run", ToolSide.CLIENT,
                                ToolPermission.EVERYONE, LabModuleRegistration.MOD_ID, new JsonObject()),
                        (context, args) -> CompletableFuture.completedFuture(textEnvelope("acceptance skill body")));
                long afterRegister = CapabilityCatalog.revision();
                String text = CapabilityExposure.textOf(CapabilityCatalog
                        .invoke(SKILL_PROBE, new JsonObject(), ToolCaller.player("lab", true), ToolSide.CLIENT)
                        .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS));
                CapabilityCatalog.unregister(SKILL_PROBE);
                long afterRemove = CapabilityCatalog.revision();
                boolean moved = afterRegister > before && afterRemove > afterRegister;
                boolean notified = seen.contains("ADDED") && seen.contains("REMOVED");
                boolean readable = text.contains("acceptance skill body");
                if (moved && notified && readable) {
                    return AcceptanceOutcome.pass(id, title,
                            "revision " + before + " -> " + afterRegister + " -> " + afterRemove
                                    + "; events " + seen);
                }
                return AcceptanceOutcome.fail(id, title, "revisionMoved=" + moved + " notified=" + notified
                        + " readable=" + readable + " events=" + seen);
            } finally {
                unsubscribe.run();
                CapabilityCatalog.unregister(SKILL_PROBE);
            }
        });
    }

    /**
     * The case that proves the bench can fail.
     *
     * <p>It must report FAIL. If it ever passes, {@link AcceptanceRunner} voids the whole run. A suite whose only
     * known-bad case comes back green is measuring nothing, which is exactly what four of the build gates were doing
     * before a mutation probe caught them.</p>
     */
    private static AcceptanceCase deliberateFailure() {
        final String id = AcceptanceReport.SELF_CHECK_ID;
        final String title = "the bench can detect a failure: this case must fail";
        return AcceptanceCase.of(id, title, () -> AcceptanceOutcome.fail(id, title,
                "deliberate failure; a PASS here means the runner cannot tell a broken case from a working one"));
    }

    /**
     * The agent facade composes discovery, invocation and reading over the live table.
     *
     * <p>The matrix listed this as the largest gap: every feature module touches {@code AgentSession} and nothing had
     * ever run it against the real registry. A probe tool and a probe skill exist only for the duration of the case.</p>
     */
    private static AcceptanceCase sessionComposesDiscoveryCallAndRead() {
        final String id = "ACC-AGT-1";
        final String title = "the agent session discovers, calls and reads through the live registry";
        return AcceptanceCase.of(id, title, () -> {
            TianshuTools.register(new SessionProbeTool(), LabModuleRegistration.MOD_ID, CapabilitySharing.NONE);
            registerProbe(SESSION_SKILL_PROBE, CapabilityKind.SKILL, "agent probe body");
            try {
                AgentSession session = AgentSession.client(ToolCaller.agent(LabModuleRegistration.MOD_ID, false, ToolCaller.DEFAULT_AUTONOMY));
                boolean discovered = session.tools().stream()
                        .anyMatch(spec -> spec.id().equals(SESSION_PROBE));
                JsonObject call = session.call(SESSION_PROBE, new JsonObject())
                        .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                JsonObject read = session.read(SESSION_SKILL_PROBE, new JsonObject())
                        .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                boolean called = call.has("ok") && call.get("ok").getAsBoolean();
                boolean readOk = "agent probe body".equals(CapabilityExposure.textOf(read));
                if (discovered && called && readOk) {
                    return AcceptanceOutcome.pass(id, title, "discovered, called and read through one session");
                }
                return AcceptanceOutcome.fail(id, title, "discovered=" + discovered
                        + " called=" + called + " read=" + readOk);
            } finally {
                TianshuTools.unregister(SESSION_PROBE);
                CapabilityCatalog.unregister(SESSION_SKILL_PROBE);
            }
        });
    }

    /**
     * The session's published contract keeps the wire protocol name and the in-flight limit the channels enforce.
     *
     * <p>The limit is read from the document rather than from the channel on purpose: a consumer sizes its own
     * batching from this number, so it has to be the number the channel really applies.</p>
     */
    private static AcceptanceCase sessionDescribesItsContract() {
        final String id = "ACC-AGT-2";
        final String title = "the session contract names the protocol and the in-flight limit";
        return AcceptanceCase.of(id, title, () -> {
            TianshuTools.register(new SessionProbeTool(), LabModuleRegistration.MOD_ID, CapabilitySharing.NONE);
            try {
                JsonObject contract = AgentSession.client(ToolCaller.agent(LabModuleRegistration.MOD_ID, false, ToolCaller.DEFAULT_AUTONOMY)).describe();
                String protocol = contract.has("protocol") ? contract.get("protocol").getAsString() : "";
                int limit = contract.getAsJsonObject("limits").get("maxInFlightPerCaller").getAsInt();
                boolean namesProbe = contract.getAsJsonArray("tools").toString().contains(SESSION_PROBE.toString());
                if (AgentSession.PROTOCOL.equals(protocol) && limit == 8 && namesProbe) {
                    return AcceptanceOutcome.pass(id, title,
                            "protocol=" + protocol + " maxInFlightPerCaller=" + limit + ", probe listed");
                }
                return AcceptanceOutcome.fail(id, title, "protocol=" + protocol + " limit=" + limit
                        + " namesProbe=" + namesProbe);
            } finally {
                TianshuTools.unregister(SESSION_PROBE);
            }
        });
    }

    /** A subscription must stop delivering once it is cancelled, or every consumer leaks a listener per session. */
    private static AcceptanceCase sessionStopsNotifyingAfterUnsubscribe() {
        final String id = "ACC-AGT-3";
        final String title = "a session stops notifying a change listener after it unsubscribes";
        return AcceptanceCase.of(id, title, () -> {
            AgentSession session = AgentSession.client(ToolCaller.agent(LabModuleRegistration.MOD_ID, false, ToolCaller.DEFAULT_AUTONOMY));
            java.util.concurrent.atomic.AtomicInteger delivered = new java.util.concurrent.atomic.AtomicInteger();
            Runnable unsubscribe = session.onChange(change -> delivered.incrementAndGet());
            try {
                registerProbe(SESSION_SKILL_PROBE, CapabilityKind.SKILL, "one");
                if (delivered.get() == 0) {
                    return AcceptanceOutcome.fail(id, title, "the subscription never received the first change");
                }
                unsubscribe.run();
                int mark = delivered.get();
                CapabilityCatalog.unregister(SESSION_SKILL_PROBE);
                registerProbe(SESSION_SKILL_PROBE, CapabilityKind.SKILL, "two");
                if (delivered.get() == mark) {
                    return AcceptanceOutcome.pass(id, title,
                            "first change delivered, nothing delivered after unsubscribe");
                }
                return AcceptanceOutcome.fail(id, title,
                        (delivered.get() - mark) + " change(s) delivered after unsubscribing");
            } finally {
                unsubscribe.run();
                CapabilityCatalog.unregister(SESSION_SKILL_PROBE);
            }
        });
    }

    /**
     * A handler that never answers must be cut off by the five-second budget instead of pinning the caller.
     *
     * <p>This is what makes the budget real: the handler runs on the capability pool precisely so the caller's
     * future can time out when the handler does not return one of its own.</p>
     */
    private static AcceptanceCase aCapabilityThatHangsIsCutOffByTheBudget() {
        final String id = "ACC-CAP-1";
        final String title = "a capability that never answers is cut off by the five-second budget";
        return AcceptanceCase.of(id, title, () -> {
            CapabilityCatalog.unregister(HANG_PROBE);
            CapabilityCatalog.register(probeDescriptor(HANG_PROBE, CapabilityKind.SKILL, "never answers"),
                    (context, args) -> new CompletableFuture<>());
            long start = System.nanoTime();
            try {
                JsonObject envelope = CapabilityCatalog
                        .invoke(HANG_PROBE, new JsonObject(), ToolCaller.player("lab", true), ToolSide.CLIENT)
                        .get(20, TimeUnit.SECONDS);
                long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
                boolean refused = !envelope.has("ok") || !envelope.get("ok").getAsBoolean();
                boolean inBudget = elapsedMs >= 4_500L && elapsedMs <= 12_000L;
                if (refused && inBudget) {
                    return AcceptanceOutcome.pass(id, title,
                            "returned code " + codeOf(envelope) + " after " + elapsedMs + " ms");
                }
                return AcceptanceOutcome.fail(id, title,
                        "refused=" + refused + " elapsedMs=" + elapsedMs + " envelope=" + envelope);
            } finally {
                CapabilityCatalog.unregister(HANG_PROBE);
            }
        });
    }

    /**
     * The read tool hands the requested page to the provider, unchanged.
     *
     * <p>Only the plumbing is checked here, on purpose: the navigation footer belongs to the providers'
     * {@code TextPages} helper and is tested with it. This case covers the plumbing only: the tool's {@code page} argument survives the boundary as a provider argument rather than being dropped or rewritten.</p>
     */
    private static AcceptanceCase theReadToolPassesThePageToTheProvider() {
        final String id = "ACC-CAP-2";
        final String title = "the read tool hands the requested page to the provider";
        return AcceptanceCase.of(id, title, () -> {
            CapabilityCatalog.unregister(LONG_PROBE);
            CapabilityCatalog.register(probeDescriptor(LONG_PROBE, CapabilityKind.RESOURCE, "a paged text"),
                    (context, args) -> {
                        JsonObject envelope = new JsonObject();
                        envelope.addProperty("ok", true);
                        envelope.addProperty("text", args.has("page")
                                ? "received page " + args.get("page").getAsInt() : "received no page");
                        return CompletableFuture.completedFuture(envelope);
                    });
            try {
                String first = resultText(readPage(1));
                String second = resultText(readPage(2));
                if (first.contains("received page 1") && second.contains("received page 2")) {
                    return AcceptanceOutcome.pass(id, title, "page 1 and page 2 both reached the provider");
                }
                return AcceptanceOutcome.fail(id, title, "page 1 gave \"" + first + "\", page 2 gave \"" + second + "\"");
            } finally {
                CapabilityCatalog.unregister(LONG_PROBE);
            }
        });
    }

    /**
     * A diagnostic event must refuse a blank identity and keep its attributes.
     *
     * <p>The bench relies on this itself: every run publishes {@code acceptance.run}, and an event that silently lost
     * its code or its attributes would leave a green run with no evidence that it happened.</p>
     */
    private static AcceptanceCase diagnosticEventsValidateTheirIdentity() {
        final String id = "ACC-DIAG-1";
        final String title = "a diagnostic event refuses a blank identity and keeps its attributes";
        return AcceptanceCase.of(id, title, () -> {
            DiagnosticEvent event = DiagnosticEvent.now(LabModule.MODULE_ID, "acceptance.probe",
                    DiagnosticSeverity.INFO, DiagnosticPrivacy.PUBLIC, Map.of("k", "v"));
            boolean kept = "v".equals(event.attributes().get("k"));
            boolean blankCodeRefused = refusesIllegalArgument(() -> DiagnosticEvent.now(LabModule.MODULE_ID, " ",
                    DiagnosticSeverity.INFO, DiagnosticPrivacy.PUBLIC, Map.of()));
            boolean blankKeyRefused = refusesIllegalArgument(() -> DiagnosticEvent.now(LabModule.MODULE_ID,
                    "acceptance.probe", DiagnosticSeverity.INFO, DiagnosticPrivacy.PUBLIC, Map.of(" ", "v")));
            if (kept && blankCodeRefused && blankKeyRefused) {
                return AcceptanceOutcome.pass(id, title, "attributes kept; blank code and blank key refused");
            }
            return AcceptanceOutcome.fail(id, title, "attributesKept=" + kept
                    + " blankCodeRefused=" + blankCodeRefused + " blankKeyRefused=" + blankKeyRefused);
        });
    }

    /**
     * A settings session must declare where its values reach disk.
     *
     * <p>Before this was mandatory, a module could build a session that reported "saved" while nothing was ever
     * written — the UI said success and a restart proved it wrong. The refusal has to keep naming the module, or the
     * module author reads "a session must declare persist" and still does not know which page is at fault.</p>
     */
    private static AcceptanceCase aSettingsSessionMustDeclareWhereItPersists() {
        final String id = "ACC-SET-1";
        final String title = "a settings session refuses to build without a persist step, naming the module";
        return AcceptanceCase.of(id, title, () -> {
            String moduleId = "lab-acceptance-probe";
            boolean refused = false;
            String message = "";
            try {
                new ModuleSettingsSessionBuilder(moduleId).build();
            } catch (IllegalStateException expected) {
                refused = true;
                message = String.valueOf(expected.getMessage());
            }
            boolean built = true;
            try {
                new ModuleSettingsSessionBuilder(moduleId).persist(() -> {
                }).build();
            } catch (RuntimeException failure) {
                built = false;
            }
            if (refused && built && message.contains(moduleId)) {
                return AcceptanceOutcome.pass(id, title, "refused without persist and accepted with one");
            }
            return AcceptanceOutcome.fail(id, title, "refused=" + refused + " built=" + built
                    + " message=" + message);
        });
    }

    private static void registerProbe(CapabilityId probe, CapabilityKind kind, String text) {
        CapabilityCatalog.unregister(probe);
        CapabilityCatalog.register(probeDescriptor(probe, kind, "registered by the lab acceptance run"),
                (context, args) -> CompletableFuture.completedFuture(textEnvelope(text)));
    }

    private static CapabilityDescriptor probeDescriptor(CapabilityId probe, CapabilityKind kind, String description) {
        return new CapabilityDescriptor(probe, kind, CapabilityBinding.LOCAL, description, ToolSide.CLIENT,
                ToolPermission.EVERYONE, LabModuleRegistration.MOD_ID, new JsonObject());
    }

    private static JsonObject readPage(int page) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("id", LONG_PROBE.toString());
        args.addProperty("page", page);
        return call(READ_TOOL, args, ToolCaller.player("lab", true));
    }

    private static String resultText(JsonObject envelope) {
        JsonElement result = envelope.get("result");
        if (result != null && result.isJsonObject()) {
            JsonElement text = result.getAsJsonObject().get("text");
            if (text != null && text.isJsonPrimitive()) {
                return text.getAsString();
            }
        }
        return CapabilityExposure.textOf(envelope);
    }


    private static boolean refusesIllegalArgument(Runnable action) {
        try {
            action.run();
            return false;
        } catch (IllegalArgumentException expected) {
            return true;
        }
    }

    /**
     * Every tool schema a model can read declares how it treats undeclared fields.
     *
     * <p>Reads the table, calls nothing — so it is safe to point at write tools. This is the lock on the platform rule
     * that the first in-game run exposed: the validator defaults to refusing undeclared fields, and the published
     * schema has to say so, or the document and the check disagree.</p>
     */
    private static AcceptanceCase publishedSchemasDeclareStrictness() {
        final String id = "ACC-ARG-3";
        final String title = "every published tool schema declares how it treats undeclared fields";
        return AcceptanceCase.of(id, title, () -> {
            int checked = 0;
            List<String> loose = new ArrayList<>();
            for (CapabilityDescriptor descriptor : CapabilityCatalog.list()) {
                if (!descriptor.kind().equals(CapabilityKind.TOOL)) {
                    continue;
                }
                JsonElement published = descriptor.attributes().get("argsSchema");
                if (published == null || !published.isJsonObject()) {
                    continue;
                }
                JsonObject schema = published.getAsJsonObject();
                if (!schema.has("properties")) {
                    continue;
                }
                checked++;
                if (!schema.has("additionalProperties")) {
                    loose.add(descriptor.id().toString());
                }
            }
            if (checked == 0) {
                return AcceptanceOutcome.skip(id, title, "no tool publishes an object argument schema");
            }
            if (loose.isEmpty()) {
                return AcceptanceOutcome.pass(id, title, checked + " schemas all declare their strictness");
            }
            return AcceptanceOutcome.fail(id, title, loose.size() + " of " + checked
                    + " do not declare it: " + loose.subList(0, Math.min(loose.size(), 5)));
        });
    }

    /**
     * The published contract names every tool the session lists.
     *
     * <p>Checked as containment, not equality: the contract is a document a consumer batches from, and a document that
     * silently drops a tool while {@code tools()} still returns it is the same two-views disagreement as ACC-EXP-1.</p>
     */
    private static AcceptanceCase theContractNamesEveryToolTheSessionLists() {
        final String id = "ACC-AGT-4";
        final String title = "the session contract names every tool the session itself lists";
        return AcceptanceCase.of(id, title, () -> {
            AgentSession session = AgentSession.client(ToolCaller.agent(LabModuleRegistration.MOD_ID, false, ToolCaller.DEFAULT_AUTONOMY));
            JsonObject contract = session.describe();
            if (!contract.has("tools") || !contract.get("tools").isJsonArray()) {
                return AcceptanceOutcome.fail(id, title, "the contract has no tools array");
            }
            String published = contract.getAsJsonArray("tools").toString();
            List<String> missing = new ArrayList<>();
            for (ToolSpec spec : session.tools()) {
                if (!published.contains(spec.id().toString())) {
                    missing.add(spec.id().toString());
                }
            }
            int listed = session.tools().size();
            if (listed == 0) {
                return AcceptanceOutcome.skip(id, title, "the session lists no tool at all");
            }
            if (missing.isEmpty()) {
                return AcceptanceOutcome.pass(id, title, listed + " tools all named in the contract");
            }
            return AcceptanceOutcome.fail(id, title, "missing from the contract: " + missing);
        });
    }

    /**
     * A snapshot a consumer already holds keeps the rows it was taken with.
     *
     * <p>This is what lets a consumer quote a revision and its content together. A mutable view here would make every
     * cached document describe a table that never existed at the revision it claims.</p>
     */
    private static AcceptanceCase anOlderSnapshotKeepsItsOwnRows() {
        final String id = "ACC-CAT-2";
        final String title = "a snapshot taken before a change keeps its own rows and revision";
        return AcceptanceCase.of(id, title, () -> {
            CapabilityCatalog.Snapshot before = CapabilityCatalog.snapshot();
            int sizeBefore = before.descriptors().size();
            registerProbe(SKILL_PROBE, CapabilityKind.SKILL, "snapshot probe");
            try {
                boolean keptSize = before.descriptors().size() == sizeBefore;
                boolean keptRows = before.descriptors().stream()
                        .noneMatch(descriptor -> descriptor.id().equals(SKILL_PROBE));
                CapabilityCatalog.Snapshot after = CapabilityCatalog.snapshot();
                if (keptSize && keptRows && after.revision() > before.revision()) {
                    return AcceptanceOutcome.pass(id, title,
                            "revision " + before.revision() + " kept " + sizeBefore + " rows");
                }
                return AcceptanceOutcome.fail(id, title, "keptSize=" + keptSize + " keptRows=" + keptRows
                        + " revisionMoved=" + (after.revision() > before.revision()));
            } finally {
                CapabilityCatalog.unregister(SKILL_PROBE);
            }
        });
    }

    /** Called with no id, the read tool answers with a listing instead of a result. */
    private static AcceptanceCase theReadToolListsWithoutAnId() {
        final String id = "ACC-EXP-5";
        final String title = "the read tool answers a listing when it is called without an id";
        return AcceptanceCase.of(id, title, () -> {
            String listing = resultText(call(READ_TOOL, new JsonObject(), ToolCaller.player("lab", true)));
            if (listing == null || listing.isBlank()) {
                return AcceptanceOutcome.fail(id, title, "the listing was empty");
            }
            boolean namesSomething = listing.contains("tianshu:");
            if (namesSomething) {
                return AcceptanceOutcome.pass(id, title, listing.length() + " characters of listing");
            }
            return AcceptanceOutcome.fail(id, title, "the listing names no capability: " + listing);
        });
    }

    /**
     * One listener that throws must not stop the others from being told.
     *
     * <p>Third-party consumers subscribe too; a broken one taking the notification path down would turn a broken
     * integration into a broken registry.</p>
     */
    private static AcceptanceCase aThrowingChangeListenerDoesNotStarveTheOthers() {
        final String id = "ACC-DIAG-2";
        final String title = "a throwing change listener does not stop the listener registered after it";
        return AcceptanceCase.of(id, title, () -> {
            java.util.concurrent.atomic.AtomicInteger delivered = new java.util.concurrent.atomic.AtomicInteger();
            Runnable exploding = CapabilityCatalog.subscribe(change -> {
                throw new IllegalStateException("listener exploded on purpose");
            });
            Runnable healthy = CapabilityCatalog.subscribe(change -> delivered.incrementAndGet());
            try {
                registerProbe(SKILL_PROBE, CapabilityKind.SKILL, "listener isolation probe");
                if (delivered.get() > 0) {
                    return AcceptanceOutcome.pass(id, title,
                            "the later listener was told " + delivered.get() + " time(s) despite the throw");
                }
                return AcceptanceOutcome.fail(id, title, "the throwing listener starved the one after it");
            } finally {
                exploding.run();
                healthy.run();
                CapabilityCatalog.unregister(SKILL_PROBE);
            }
        });
    }

    /** An id nobody registered answers with an envelope code, so a consumer reads a result instead of catching. */
    private static AcceptanceCase anUnknownCapabilityIsAnEnvelopeNotAnException() {
        final String id = "ACC-CAP-3";
        final String title = "invoking an unregistered capability answers UNKNOWN_CAPABILITY, not a throw";
        return AcceptanceCase.of(id, title, () -> {
            CapabilityId missing = CapabilityId.of("lab", "acceptance-missing");
            CapabilityCatalog.unregister(missing);
            JsonObject envelope = CapabilityCatalog
                    .invoke(missing, new JsonObject(), ToolCaller.player("lab", true), ToolSide.CLIENT)
                    .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            String code = codeOf(envelope);
            if ("UNKNOWN_CAPABILITY".equals(code)) {
                return AcceptanceOutcome.pass(id, title, "UNKNOWN_CAPABILITY envelope");
            }
            return AcceptanceOutcome.fail(id, title, "code=" + code + " envelope=" + envelope);
        });
    }

    /**
     * A provider that fails becomes a failed envelope on the same path as a provider that succeeds.
     *
     * <p>Otherwise every consumer needs two error paths — one for a code and one for an exception — and the second one
     * is the one nobody writes.</p>
     */
    private static AcceptanceCase aFailingHandlerBecomesAFailedEnvelope() {
        final String id = "ACC-CAP-4";
        final String title = "a provider that fails is reported as a failed envelope";
        return AcceptanceCase.of(id, title, () -> {
            CapabilityCatalog.unregister(FAILING_PROBE);
            CapabilityCatalog.register(probeDescriptor(FAILING_PROBE, CapabilityKind.RESOURCE, "always fails"),
                    (context, args) -> CompletableFuture.failedFuture(new IllegalStateException("provider failed")));
            try {
                JsonObject envelope = CapabilityCatalog
                        .invoke(FAILING_PROBE, new JsonObject(), ToolCaller.player("lab", true), ToolSide.CLIENT)
                        .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                boolean failed = envelope.has("ok") && !envelope.get("ok").getAsBoolean();
                if (failed) {
                    return AcceptanceOutcome.pass(id, title, "failed envelope with code " + codeOf(envelope));
                }
                return AcceptanceOutcome.fail(id, title, "envelope=" + envelope);
            } finally {
                CapabilityCatalog.unregister(FAILING_PROBE);
            }
        });
    }

    /** Both id families share one grammar, so every registered tool id must survive a parse round trip. */
    private static AcceptanceCase toolIdsRoundTripThroughTheSharedGrammar() {
        final String id = "ACC-EXP-6";
        final String title = "every registered tool id round-trips through the shared id grammar";
        return AcceptanceCase.of(id, title, () -> {
            List<String> broken = new ArrayList<>();
            int checked = 0;
            for (CapabilityDescriptor descriptor : CapabilityCatalog.list()) {
                if (!descriptor.kind().equals(CapabilityKind.TOOL)) {
                    continue;
                }
                checked++;
                try {
                    if (!CapabilityId.parse(descriptor.id().toString()).equals(descriptor.id())) {
                        broken.add(descriptor.id().toString());
                    }
                } catch (RuntimeException rejected) {
                    broken.add(descriptor.id() + " (" + rejected.getClass().getSimpleName() + ")");
                }
            }
            if (checked == 0) {
                return AcceptanceOutcome.skip(id, title, "no tool is registered yet");
            }
            if (broken.isEmpty()) {
                return AcceptanceOutcome.pass(id, title, checked + " ids round-trip");
            }
            return AcceptanceOutcome.fail(id, title, "not parseable: " + broken);
        });
    }

    /** A consumer renders every row it is given; a blank description or provider makes one row unreadable. */
    private static AcceptanceCase everyToolRowIsUsableByAConsumer() {
        final String id = "ACC-EXP-7";
        final String title = "every tool row has a description and a provider a consumer can show";
        return AcceptanceCase.of(id, title, () -> {
            List<String> unusable = new ArrayList<>();
            int checked = 0;
            for (CapabilityDescriptor descriptor : CapabilityCatalog.list()) {
                if (!descriptor.kind().equals(CapabilityKind.TOOL)) {
                    continue;
                }
                checked++;
                boolean described = descriptor.description() != null && !descriptor.description().isBlank();
                boolean provided = descriptor.provider() != null && !descriptor.provider().isBlank();
                if (!described || !provided) {
                    unusable.add(descriptor.id() + (described ? "" : " (no description)")
                            + (provided ? "" : " (no provider)"));
                }
            }
            if (checked == 0) {
                return AcceptanceOutcome.skip(id, title, "no tool is registered yet");
            }
            if (unusable.isEmpty()) {
                return AcceptanceOutcome.pass(id, title, checked + " rows are renderable");
            }
            return AcceptanceOutcome.fail(id, title, "unusable rows: " + unusable);
        });
    }

    /**
     * Switching a tool off and back on reaches the listeners as updates.
     *
     * <p>The mirror in the table is what a consumer reads, so a switch that only changed the tool registry would leave
     * every cached view showing the old state — and the state restored here is whatever it was before the case.</p>
     */
    private static AcceptanceCase flippingAToolReachesTheListeners() {
        final String id = "ACC-CAT-3";
        final String title = "switching a tool off and on again reaches the change listeners";
        return AcceptanceCase.of(id, title, () -> {
            java.util.concurrent.atomic.AtomicInteger updates = new java.util.concurrent.atomic.AtomicInteger();
            Runnable unsubscribe = CapabilityCatalog.subscribe(change -> {
                if (change.descriptor().id().equals(READ_CAPABILITY)
                        && change.action() == com.rheinmetal.tianshu.api.capability.CapabilityChange.Action.UPDATED) {
                    updates.incrementAndGet();
                }
            });
            try {
                TianshuTools.setEnabled(READ_TOOL, false);
                TianshuTools.clearEnabledOverride(READ_TOOL);
                if (updates.get() >= 2) {
                    return AcceptanceOutcome.pass(id, title, updates.get() + " UPDATED events delivered");
                }
                return AcceptanceOutcome.fail(id, title, "only " + updates.get() + " UPDATED event(s) delivered");
            } finally {
                unsubscribe.run();
                TianshuTools.clearEnabledOverride(READ_TOOL);
            }
        });
    }

    /**
     * A wider tier never hides a tool a narrower one could see.
     *
     * <p>The tiers are ordered for a reason: a module that grants itself more autonomy must not lose capabilities it
     * had, or every decision to widen becomes a trade the author cannot predict.</p>
     */
    private static AcceptanceCase higherTiersOnlyEverAddTools() {
        final String id = "ACC-EXP-8";
        final String title = "a wider autonomy tier only ever adds tools, never removes them";
        return AcceptanceCase.of(id, title, () -> {
            Set<String> readOnly = listedIds(ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.READ_ONLY));
            Set<String> conservative = listedIds(ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.CONSERVATIVE));
            Set<String> full = listedIds(ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL));
            if (readOnly.isEmpty()) {
                return AcceptanceOutcome.skip(id, title, "no tool is visible even at the widest tier");
            }
            Set<String> missingFromConservative = new TreeSet<>(readOnly);
            missingFromConservative.removeAll(conservative);
            Set<String> missingFromFull = new TreeSet<>(conservative);
            missingFromFull.removeAll(full);
            if (missingFromConservative.isEmpty() && missingFromFull.isEmpty()) {
                return AcceptanceOutcome.pass(id, title, "read-only " + readOnly.size()
                        + " ⊆ conservative " + conservative.size() + " ⊆ full " + full.size());
            }
            return AcceptanceOutcome.fail(id, title, "lost when widening: " + missingFromConservative
                    + " then " + missingFromFull);
        });
    }

    /** Reading the table must not change it; two identical reads are the cheapest proof of that. */
    private static AcceptanceCase twoReadsOfTheTableAgree() {
        final String id = "ACC-EXP-9";
        final String title = "two consecutive reads of the table agree and change nothing";
        return AcceptanceCase.of(id, title, () -> {
            ToolCaller caller = ToolCaller.player("lab", true);
            long firstRevision = CapabilityCatalog.revision();
            Set<String> first = listedIds(caller);
            Set<String> exposedFirst = new TreeSet<>();
            for (CapabilityDescriptor descriptor : CapabilityExposure.exposed(caller, ToolSide.CLIENT)) {
                exposedFirst.add(descriptor.id().toString());
            }
            Set<String> second = listedIds(caller);
            long secondRevision = CapabilityCatalog.revision();
            if (first.isEmpty()) {
                return AcceptanceOutcome.skip(id, title, "no tool is registered yet");
            }
            boolean stable = first.equals(second);
            boolean untouched = firstRevision == secondRevision;
            boolean exposureStable = exposedFirst.containsAll(second);
            if (stable && untouched && exposureStable) {
                return AcceptanceOutcome.pass(id, title,
                        first.size() + " ids stable across two reads, revision " + firstRevision);
            }
            return AcceptanceOutcome.fail(id, title, "stable=" + stable + " untouched=" + untouched
                    + " exposureCoversCatalogue=" + exposureStable);
        });
    }

    /** A null attribute value is normalised, not carried as null into the diagnostics writer. */
    private static AcceptanceCase aNullAttributeValueIsNormalized() {
        final String id = "ACC-DIAG-3";
        final String title = "a null diagnostic attribute value is normalised to an empty string";
        return AcceptanceCase.of(id, title, () -> {
            java.util.Map<String, String> attributes = new java.util.LinkedHashMap<>();
            attributes.put("present", "value");
            attributes.put("absent", null);
            DiagnosticEvent event = DiagnosticEvent.now(LabModule.MODULE_ID, "acceptance.probe.null",
                    DiagnosticSeverity.INFO, DiagnosticPrivacy.PUBLIC, attributes);
            String normalized = event.attributes().get("absent");
            if ("".equals(normalized) && "value".equals(event.attributes().get("present"))) {
                return AcceptanceOutcome.pass(id, title, "null became \"\", the other value was kept");
            }
            return AcceptanceOutcome.fail(id, title, "normalized=" + normalized
                    + " attributes=" + event.attributes());
        });
    }

    /**
     * A skill, a resource and a prompt each resolve through the one read tool, and a prompt's arguments reach it.
     *
     * <p>One tool serves three kinds; a kind that cannot be read is a capability a model is told exists and cannot
     * use. The prompt pair is there because rendering is the only kind-specific work left in that path.</p>
     */
    private static AcceptanceCase everyCapabilityKindResolves() {
        final String id = "ACC-CAP-5";
        final String title = "a skill, a resource and a prompt all resolve, and prompt arguments change the text";
        return AcceptanceCase.of(id, title, () -> {
            String skill = resultText(readCapability("tianshu:player-tools", null));
            String resource = resultText(readCapability("tianshu:game-basics", null));
            JsonObject twoLines = new JsonObject();
            twoLines.addProperty("lines", "2");
            JsonObject fiveLines = new JsonObject();
            fiveLines.addProperty("lines", "5");
            String shortPrompt = resultText(readCapability("tianshu:concise", twoLines));
            String longPrompt = resultText(readCapability("tianshu:concise", fiveLines));
            boolean skillOk = !skill.isBlank();
            boolean resourceOk = !resource.isBlank();
            boolean promptTemplated = !shortPrompt.isBlank() && !longPrompt.isBlank()
                    && !shortPrompt.equals(longPrompt);
            if (skillOk && resourceOk && promptTemplated) {
                return AcceptanceOutcome.pass(id, title, "skill " + skill.length() + "c, resource "
                        + resource.length() + "c, prompt varies with its argument");
            }
            return AcceptanceOutcome.fail(id, title, "skill=" + skillOk + " resource=" + resourceOk
                    + " promptTemplated=" + promptTemplated);
        });
    }

    /** Two capabilities under one id would make the id ambiguous; the table has to refuse the second one. */
    private static AcceptanceCase aDuplicateRegistrationIsRefused() {
        final String id = "ACC-CAT-4";
        final String title = "registering one capability id twice is refused and the first row survives";
        return AcceptanceCase.of(id, title, () -> {
            registerProbe(SKILL_PROBE, CapabilityKind.SKILL, "first");
            try {
                boolean refused = false;
                try {
                    CapabilityCatalog.register(probeDescriptor(SKILL_PROBE, CapabilityKind.SKILL, "second"),
                            (context, args) -> CompletableFuture.completedFuture(textEnvelope("second")));
                } catch (IllegalArgumentException expected) {
                    refused = true;
                }
                String text = CapabilityExposure.textOf(CapabilityCatalog
                        .invoke(SKILL_PROBE, new JsonObject(), ToolCaller.player("lab", true), ToolSide.CLIENT)
                        .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS));
                boolean firstSurvived = "first".equals(text);
                if (refused && firstSurvived) {
                    return AcceptanceOutcome.pass(id, title, "second registration refused, first handler intact");
                }
                return AcceptanceOutcome.fail(id, title, "refused=" + refused + " firstSurvived=" + firstSurvived);
            } finally {
                CapabilityCatalog.unregister(SKILL_PROBE);
            }
        });
    }

    /** A failed envelope has no text; a consumer that renders it must get an empty string, not a code. */
    private static AcceptanceCase aFailedEnvelopeHasNoText() {
        final String id = "ACC-EXP-10";
        final String title = "a failed envelope yields no text for a consumer";
        return AcceptanceCase.of(id, title, () -> {
            JsonObject failed = new JsonObject();
            failed.addProperty("ok", false);
            failed.addProperty("code", "FAILED");
            failed.addProperty("message", "boom");
            String text = CapabilityExposure.textOf(failed);
            if (text.isEmpty()) {
                return AcceptanceOutcome.pass(id, title, "empty text, as declared");
            }
            return AcceptanceOutcome.fail(id, title, "a failed envelope yielded text: " + text);
        });
    }

    /** An event with no severity is a programming error and must not be silently dropped at the sink. */
    private static AcceptanceCase anEventWithoutSeverityIsRefused() {
        final String id = "ACC-DIAG-4";
        final String title = "a diagnostic event without a severity is refused at construction";
        return AcceptanceCase.of(id, title, () -> {
            boolean refused = false;
            try {
                DiagnosticEvent.now(LabModule.MODULE_ID, "acceptance.probe.null-severity", null,
                        DiagnosticPrivacy.PUBLIC, Map.of());
            } catch (RuntimeException expected) {
                refused = true;
            }
            if (refused) {
                return AcceptanceOutcome.pass(id, title, "construction refused it");
            }
            return AcceptanceOutcome.fail(id, title, "an event with no severity was accepted");
        });
    }

    // The public survival contract. Independent of runtime registration so a missing implementation fails acceptance.
    private static final Set<String> SURVIVAL_BODY_TOOLS = Set.of(
            "entity.attack", "entity.block.inspect", "entity.craft", "entity.craft.available",
            "entity.drop", "entity.equip", "entity.give", "entity.inspect",
            "entity.interact", "entity.inventory", "entity.item.inspect", "entity.item.use",
            "entity.list", "entity.look", "entity.machine", "entity.mine",
            "entity.move", "entity.pickup", "entity.place", "entity.place.line",
            "entity.release", "entity.scan", "entity.spawn", "entity.status", "entity.transfer",
            "entity.use", "entity.world.info", "entity.world.locate", "entity.world.survey",
            "entity.route", "entity.input");
    private static final String BODY_COMMAND = "entity.command.run";

    /**
     * Every {@code minecraft:entity.*} tool is registered, documented, and answers with an envelope when called empty.
     *
     * <p>An empty argument object reaches the validator. The live ACC-XEN fixtures exercise creation and release.</p>
     */
    private static AcceptanceCase everyBodyToolIsReachableAndAnswers() {
        final String id = "ACC-BDY-1";
        final String title = "every body tool is registered, documented and answers an envelope when called empty";
        return AcceptanceCase.of(id, title, () -> {
            List<ToolSpec> bodyTools = new ArrayList<>();
            ToolCaller caller = ToolCaller.player("lab", true);
            for (ToolSpec spec : TianshuTools.catalog(caller, ToolSide.CLIENT)) {
                if (spec.id().namespace().equals("minecraft") && spec.id().name().startsWith("entity.")) {
                    bodyTools.add(spec);
                }
            }
            if (bodyTools.isEmpty()) {
                return TianshuTools.serverAvailable() || LabModule.requiresServerCatalogue()
                        ? AcceptanceOutcome.fail(id, title, "the server advertised no entity tools")
                        : AcceptanceOutcome.skip(id, title, "entity tools require a Ferry server");
            }
            Set<String> names = new TreeSet<>();
            bodyTools.forEach(spec -> names.add(spec.id().name()));
            Set<String> missing = new TreeSet<>(SURVIVAL_BODY_TOOLS);
            missing.removeAll(names);
            var ceiling = TianshuRuntimePorts.find(ServerBodyAutonomyCeiling.class)
                    .map(switches -> switches.permits(BodyAutonomy.CHEAT));
            if (LabModule.requiresCheatCatalogue() || ceiling.orElse(false)) {
                if (!names.contains(BODY_COMMAND)) {
                    missing.add(BODY_COMMAND);
                }
            } else if (ceiling.isPresent() && names.contains(BODY_COMMAND)) {
                return AcceptanceOutcome.fail(id, title, "survival catalogue exposed " + BODY_COMMAND);
            }
            if (!missing.isEmpty()) {
                return AcceptanceOutcome.fail(id, title, "missing entity tools: " + missing);
            }
            List<String> undocumented = new ArrayList<>();
            boolean missingSchema = false;
            for (ToolSpec spec : bodyTools) {
                if (SkillReferences.of(CapabilityId.parse(spec.id().toString())).isEmpty()) {
                    undocumented.add(spec.id().toString());
                }
                if (spec.argsSchema() == null) {
                    missingSchema = true;
                }
            }
            List<String> unanswered = new ArrayList<>();
            for (ToolSpec spec : bodyTools) {
                try {
                    JsonObject envelope = TianshuTools
                            .callJson(spec.id(), new JsonObject(), caller, ToolSide.CLIENT)
                            .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    if (envelope == null || !envelope.has("ok")) {
                        unanswered.add(spec.id().toString());
                    }
                } catch (Exception failure) {
                    unanswered.add(spec.id() + " (" + failure.getClass().getSimpleName() + ")");
                }
            }
            if (undocumented.isEmpty() && !missingSchema && unanswered.isEmpty()) {
                return AcceptanceOutcome.pass(id, title,
                        bodyTools.size() + " tools registered, documented, and every call answered an envelope");
            }
            return AcceptanceOutcome.fail(id, title, "undocumented=" + undocumented
                    + " missingSchema=" + missingSchema + " unanswered=" + unanswered);
        });
    }

    /**
     * A module task runs on the runtime's lane, and a task that throws does not poison it.
     *
     * <p>The second half is the part worth having: an executor that abandons its lane after one failure takes every
     * later task with it, and from outside that looks exactly like "the module stopped responding".</p>
     */
    private static AcceptanceCase aModuleTaskRunsAndItsLaneSurvivesAFailure() {
        final String id = "ACC-PRT-1";
        final String title = "a module task runs on its lane, and a throwing task does not poison the lane";
        return AcceptanceCase.of(id, title, () -> {
            ModuleRuntimeAccess runtime = AcceptanceEnvironment.runtime();
            if (runtime == null) {
                return AcceptanceOutcome.skip(id, title, "no module runtime is installed; execution needs one");
            }
            CountDownLatch firstRan = new CountDownLatch(1);
            runtime.submit(ProtocolTaskSpec.builder().moduleId(LabModule.MODULE_ID).build(), firstRan::countDown);
            boolean ran = firstRan.await(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);

            runtime.submit(ProtocolTaskSpec.builder().moduleId(LabModule.MODULE_ID).build(),
                    (Runnable) () -> {
                        throw new IllegalStateException("task failed on purpose");
                    });
            CountDownLatch secondRan = new CountDownLatch(1);
            runtime.submit(ProtocolTaskSpec.builder().moduleId(LabModule.MODULE_ID).build(), secondRan::countDown);
            boolean survived = secondRan.await(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);

            if (ran && survived) {
                return AcceptanceOutcome.pass(id, title, "first task ran; the lane still ran one after a failure");
            }
            return AcceptanceOutcome.fail(id, title, "firstRan=" + ran + " survivedAFailure=" + survived);
        });
    }

    /** A block position outside the world border is refused as invalid arguments. */
    private static AcceptanceCase aBodyCoordinateOutsideTheWorldIsRefused() {
        final String id = "ACC-BDY-2";
        final String title = "a body tool refuses a block position outside the world border";
        return AcceptanceCase.of(id, title, () -> {
            if (!TianshuTools.serverAvailable()) {
                return AcceptanceOutcome.skip(id, title, "entity tools require a Ferry server");
            }
            // The body is driven the way a client really drives one: through the player-authenticated wire, by the
            // player that owns it. A body caller here would be refused as body.controller.unverified before the
            // coordinates were ever looked at, and the case would stop testing the coordinate check it is named for.
            ToolCaller caller = ToolCaller.player(localPlayerId(), true);
            ToolId target = ToolId.of("minecraft", "entity.look");
            JsonObject args = new JsonObject();
            args.addProperty("body", AcceptanceBodies.BODY_ID);
            args.addProperty("x", 40_000_000);
            args.addProperty("y", 64);
            args.addProperty("z", 0);
            AcceptanceBodies bodies = new AcceptanceBodies(localPlayerId());
            Runnable unregister = EntityActors.register(bodies);
            try {
                JsonObject envelope = call(target, args, caller);
                String code = codeOf(envelope);
                if ("INVALID_ARGS".equals(code)) {
                    return AcceptanceOutcome.pass(id, title, target + " refused the coordinate as INVALID_ARGS");
                }
                if ("UNAVAILABLE".equals(code) && shortEnvelope(envelope).contains("not present")) {
                    // The bench's body provider is a test double inside this process; a remote server has no such
                    // body, so the tool correctly reports UNAVAILABLE there. This case is single-player scoped.
                    return AcceptanceOutcome.skip(id, title,
                            "the bench's body provider runs in this process, so a remote server has no such body");
                }
                return AcceptanceOutcome.fail(id, title, target + " answered " + code + " instead"
                        + "; envelope=" + shortEnvelope(envelope));
            } finally {
                unregister.run();
            }
        });
    }

    /**
     * A body that fails verification never reaches the final path.
     *
     * <p>The whole point of verifying on the {@code .downloading} file: a promoted file is one a model load can read,
     * and a corrupt one is a crash much later with nothing in the log to explain it (`MDL-1`).</p>
     */
    private static AcceptanceCase aBodyThatFailsVerificationIsNeverPromoted() {
        final String id = "ACC-MDL-1";
        final String title = "a body that fails verification is not promoted and leaves nothing behind";
        return AcceptanceCase.of(id, title, () -> {
            Path target = downloadTarget();
            deleteQuietly(target);
            String expected = DownloadFixtures.sha256OfText("model-content");
            try (DownloadFixtures.ScriptedServer server = new DownloadFixtures.ScriptedServer()) {
                server.enqueue("wrong-content");
                ModelDownloadHttpClient client = new ModelDownloadHttpClient(
                        new DownloadFixtures.StubEnvironment(target.getParent()));
                boolean refused = false;
                try {
                    client.download(List.of(server.uri()), target, retryPolicy(1), () -> {
                    }, (downloaded, total) -> {
                    }, file -> {
                        if (!DownloadFixtures.sha256(file).equals(expected)) {
                            throw new IOException("checksum mismatch");
                        }
                    });
                } catch (IOException expectedFailure) {
                    refused = true;
                }
                boolean absent = !Files.exists(target);
                boolean noTemporary = !Files.exists(temporaryOf(target));
                if (refused && absent && noTemporary) {
                    return AcceptanceOutcome.pass(id, title, "refused, nothing promoted, no temporary left");
                }
                return AcceptanceOutcome.fail(id, title, "refused=" + refused
                        + " promoted=" + !absent + " temporaryLeft=" + !noTemporary);
            } finally {
                deleteQuietly(target);
            }
        });
    }

    /**
     * A corrupt body is re-downloaded rather than turned into a failed install.
     *
     * <p>The verification sits inside the attempt loop, so the second answer is fetched from the same host instead of
     * giving up (`MDL-1`). An install that fails because one response was corrupt is a bug the user reads as "the
     * model will not download".</p>
     */
    private static AcceptanceCase aCorruptBodyIsRetriedBeforeTheInstallFails() {
        final String id = "ACC-MDL-2";
        final String title = "a corrupt body is retried inside the attempt loop and the good bytes are installed";
        return AcceptanceCase.of(id, title, () -> {
            Path target = downloadTarget();
            deleteQuietly(target);
            String expected = DownloadFixtures.sha256OfText("model-content");
            try (DownloadFixtures.ScriptedServer server = new DownloadFixtures.ScriptedServer()) {
                server.enqueue("wrong-content");
                server.enqueue("model-content");
                ModelDownloadHttpClient client = new ModelDownloadHttpClient(
                        new DownloadFixtures.StubEnvironment(target.getParent()));
                boolean installed = false;
                try {
                    client.download(List.of(server.uri()), target, retryPolicy(2), () -> {
                    }, (downloaded, total) -> {
                    }, file -> {
                        if (!DownloadFixtures.sha256(file).equals(expected)) {
                            throw new IOException("checksum mismatch");
                        }
                    });
                    installed = true;
                } catch (IOException failure) {
                    return AcceptanceOutcome.fail(id, title, "the retry did not rescue the install: "
                            + failure.getMessage() + " served=" + server.servedCount()
                            + (failure.getSuppressed().length == 0 ? ""
                                    : " cause=" + failure.getSuppressed()[0].getMessage()));
                }
                String content = installed && Files.exists(target)
                        ? Files.readString(target, java.nio.charset.StandardCharsets.UTF_8) : "";
                boolean good = "model-content".equals(content);
                if (installed && good && server.servedCount() == 2) {
                    return AcceptanceOutcome.pass(id, title, "two responses served, the second one installed");
                }
                return AcceptanceOutcome.fail(id, title, "installed=" + installed + " content=\"" + content
                        + "\" served=" + server.servedCount());
            } finally {
                deleteQuietly(target);
            }
        });
    }

    /**
     * With a world loaded, the game context names the player and every capture it offers is a real value.
     *
     * <p>This is the read side of every client tool: a capture that returns null or a blank id makes a tool answer
     * something invented. Needs a world, so it skips when the bench runs at boot.</p>
     */
    private static AcceptanceCase theGameContextDescribesALoadedWorld() {
        final String id = "ACC-GAME-1";
        final String title = "with a world loaded the game context names the player and fills every capture";
        return AcceptanceCase.of(id, title, () -> {
            ClientGameContextPort context = AcceptanceEnvironment.gameContext();
            if (context == null) {
                return AcceptanceOutcome.skip(id, title, "no game context is installed in this run");
            }
            return AcceptanceEnvironment.readGame(game -> {
                String player = game.playerId();
                if (player == null || player.isBlank()) {
                    return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is no player to describe");
                }
                List<String> empty = new ArrayList<>();
                if (game.capturePlayerStatus() == null) {
                    empty.add("status");
                }
                List<GameInventoryEntry> inventory = game.captureInventory();
                if (inventory == null) {
                    empty.add("inventory");
                }
                if (game.captureEnvironment() == null) {
                    empty.add("environment");
                }
                if (game.capturePlayerPose() == null) {
                    empty.add("pose");
                }
                if (game.captureVitals() == null) {
                    empty.add("vitals");
                }
                if (empty.isEmpty()) {
                    return AcceptanceOutcome.pass(id, title, "player " + player + ", all captures present, "
                            + inventory.size() + " inventory slots");
                }
                return AcceptanceOutcome.fail(id, title, "null captures: " + empty);
            });
        });
    }

    /**
     * The captures a caller may take at any moment do not throw.
     *
     * <p>Tools call these from several threads; a capture that throws on an empty hand or a closed container turns a
     * query into an exception instead of an answer. The pair that legitimately has no value (a block being aimed at, an
     * open container) may be null — this only asserts that asking is safe.</p>
     */
    private static AcceptanceCase theGameContextCapturesDoNotThrow() {
        final String id = "ACC-GAME-2";
        final String title = "every game-context capture answers without throwing";
        return AcceptanceCase.of(id, title, () -> {
            ClientGameContextPort context = AcceptanceEnvironment.gameContext();
            if (context == null) {
                return AcceptanceOutcome.skip(id, title, "no game context is installed in this run");
            }
            List<String> threw = new ArrayList<>();
            return AcceptanceEnvironment.readGame(game -> {
                captureThrowing("interaction", game::captureInteraction, threw);
                captureThrowing("status", game::capturePlayerStatus, threw);
                captureThrowing("inventory", game::captureInventory, threw);
                captureThrowing("equipment", game::captureEquipment, threw);
                captureThrowing("effects", game::captureEffects, threw);
                captureThrowing("environment", game::captureEnvironment, threw);
                captureThrowing("blockTarget", game::captureBlockTarget, threw);
                captureThrowing("pose", game::capturePlayerPose, threw);
                captureThrowing("vitals", game::captureVitals, threw);
                captureThrowing("openContainer", game::captureOpenContainer, threw);
                captureThrowing("playerList", game::capturePlayerList, threw);
                if (threw.isEmpty()) {
                    return AcceptanceOutcome.pass(id, title, "all 11 captures answered");
                }
                return AcceptanceOutcome.fail(id, title, "threw: " + threw);
            });
        });
    }

    /**
     * A player commands a body it owns, and the command reaches the body's port.
     *
     * <p>This is the path the tools actually have: body tools are server tools, and the wire carries a player. The
     * command therefore executes on the authoritative side as that player, which is also what an assistant looks like
     * from the server's point of view.</p>
     */
    private static AcceptanceCase aPlayerCommandsTheBodyItOwns() {
        final String id = "ACC-BDY-3";
        final String title = "a player commands the body it owns through the wire, and the command reaches the port";
        return AcceptanceCase.of(id, title, () -> {
            String owner = localPlayerId();
            if (owner == null) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is no player to own the body");
            }
            if (!offered(ToolId.of("minecraft", "entity.look"))) {
                return notOfferedHere(id, title, ToolId.of("minecraft", "entity.look"));
            }
            AcceptanceBodies bodies = new AcceptanceBodies(owner);
            Runnable unregister = EntityActors.register(bodies);
            try {
                JsonObject args = new JsonObject();
                args.addProperty("body", AcceptanceBodies.BODY_ID);
                args.addProperty("x", 10);
                args.addProperty("y", 64);
                args.addProperty("z", 10);
                JsonObject envelope = callEnabled(ToolId.of("minecraft", "entity.look"), args,
                        ToolCaller.player(owner, true));
                String code = codeOf(envelope);
                boolean ok = envelope.has("ok") && envelope.get("ok").getAsBoolean();
                boolean reachedPort = !bodies.looks().isEmpty();
                if (ok && reachedPort) {
                    return AcceptanceOutcome.pass(id, title, "the owner's look reached the body port");
                }
                if ("UNAVAILABLE".equals(code) || "UNSUPPORTED_SIDE".equals(code)) {
                    return AcceptanceOutcome.skip(id, title,
                            "no authoritative side in this session: " + shortEnvelope(envelope));
                }
                return AcceptanceOutcome.fail(id, title, "ok=" + ok + " reachedPort=" + reachedPort
                        + " envelope=" + shortEnvelope(envelope));
            } finally {
                unregister.run();
            }
        });
    }

    /**
     * A module spawns the body type it declared and moves it through the action ports.
     *
     * <p>Spawning proves the type exists; this proves the carrier behind it can be driven. Without it "declare your own
     * entity and operate it" would mean "declare it and look at it", and a type that renders but cannot walk would pass
     * every earlier case.</p>
     */
    private static AcceptanceCase aModuleDrivesTheBodyTypeItDeclared() {
        final String id = "ACC-ENT-3";
        final String title = "a module moves the body it declared through the motion port";
        return AcceptanceCase.of(id, title, () -> {
            EntitySpawnPort port = TianshuRuntimePorts.find(EntitySpawnPort.class).orElse(null);
            if (port == null) {
                return AcceptanceOutcome.skip(id, title,
                        "no spawn port on this side: the port belongs to the authoritative side of a session");
            }
            GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (pose == null || pose.dimensionId().isBlank()) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is nowhere to put a body");
            }
            EntityActor actor;
            try {
                actor = port.spawn(LabModuleRegistration.MOD_ID, DECLARED_BODY_TYPE,
                        new ActorPosition(pose.dimensionId(), pose.x(), pose.y() + 1.0D, pose.z()))
                        .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (Exception refused) {
                return AcceptanceOutcome.fail(id, title, "the spawn was refused: " + reasonOf(refused));
            }
            try {
                var motion = EntityActors.actions(ActorRef.body(actor.id(), ToolCaller.mod(LabModuleRegistration.MOD_ID)));
                ActorPosition start = AcceptanceEnvironment.awaitLanding(actor.id());
                ActorPosition target = new ActorPosition(start.dimension(),
                        start.x() + 2.0D, start.y(), start.z());
                MoveResult moved;
                try {
                    moved = motion.move(target, MoveOptions.DEFAULT)
                            .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                } catch (Exception refused) {
                    return AcceptanceOutcome.fail(id, title, "the move was refused: " + reasonOf(refused));
                }
                if (moved.outcome() != ActionOutcome.DONE && moved.outcome() != ActionOutcome.NO_EFFECT) {
                    return AcceptanceOutcome.fail(id, title,
                            "the move ended as " + moved.outcome() + ": " + moved.detail());
                }
                ActorPosition after = AcceptanceEnvironment.readServer(() ->
                        EntityActors.resolve(actor.id()).map(EntityActor::position).orElse(null));
                if (after == null) {
                    return AcceptanceOutcome.fail(id, title, "the body is no longer resolvable after moving");
                }
                double travelled = Math.abs(after.x() - start.x());
                if (travelled < 1.0D) {
                    return AcceptanceOutcome.fail(id, title,
                            "the port reported " + moved.outcome() + " but the carrier moved " + travelled + " blocks");
                }
                return AcceptanceOutcome.pass(id, title, moved.outcome() + " after travelling "
                        + String.format(java.util.Locale.ROOT, "%.1f", travelled) + " blocks");
            } finally {
                // The carrier belongs to this run: leaving it behind would have the next run load a body nobody owns.
                releaseQuietly(port, actor.id());
            }
        });
    }

    @FunctionalInterface
    private interface ReceiptCheck {
        String verify(ToolExercises.Fixtures fixtures, ToolCaller caller, String body, ActorPosition at) throws Exception;
    }

    /** Use the same authenticated connection to acquire, drive and release the body. */
    private static AcceptanceCase receiptCase(String id, String title, ReceiptCheck check) {
        return AcceptanceCase.of(id, title, () -> {
            GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (pose == null || pose.dimensionId().isBlank() || TianshuRuntimePorts.find(EntitySpawnPort.class).isEmpty()) {
                return AcceptanceOutcome.skip(id, title, "requires an integrated development world");
            }
            ToolCaller caller = ToolCaller.agent(LabModuleRegistration.MOD_ID, false, ToolAutonomy.CONSERVATIVE);
            try (var fixtures = new ToolExercises.Fixtures()) {
                // Keep the player outside the pickup area so the test drop stays available to the body.
                String body = fixtures.spawnViaTool(caller, ToolSide.CLIENT,
                        bodyAt(DECLARED_BODY_TYPE, pose.dimensionId(), Math.floor(pose.x()) + 5.5D,
                                pose.y() + 1, Math.floor(pose.z()) + 0.5D), pose.dimensionId());
                ActorPosition at = AcceptanceEnvironment.awaitLanding(body);
                try {
                    return AcceptanceOutcome.pass(id, title, check.verify(fixtures, caller, body, at));
                } catch (ToolExercises.NotApplicable unavailable) {
                    return AcceptanceOutcome.skip(id, title, unavailable.getMessage());
                }
            }
        });
    }

    private static final String DIRT = "minecraft:dirt";

    private static AcceptanceCase breakingABlockLeavesAReceipt() {
        return receiptCase("ACC-RPT-1", "mining reports a ground drop before pickup adds it to the pack",
                (fixtures, caller, body, at) -> {
                    int[] spot = dirtSample(body, caller, at);
                    requireClearGround(body, caller, MINE_SWEEP_RADIUS);
                    int before = countOf(bodyInventoryView(body, caller), DIRT);
                    fixtures.own(() -> restoreDirt(body, caller, spot));
                    JsonObject mine = resultOf(callPaced(tool("entity.mine"),
                            args("body", body, "x", spot[0], "y", spot[1], "z", spot[2]),
                            caller, ToolSide.CLIENT, MINE_BREAK_TIMEOUT_SECONDS));
                    JsonObject report = bodyReceipt(mine, body, "DONE");
                    JsonArray changes = report.getAsJsonArray("blocks");
                    String after = bodyBlockAt(body, caller, spot);
                    if (!"DONE".equals(stringOf(mine, "outcome")) || !"minecraft:air".equals(after)
                            || !"PARTIAL".equals(stringOf(report, "attribution")) || !report.get("changed").getAsBoolean()
                            || changes.size() != 1 || !oneDirt(report.getAsJsonArray("drops"))
                            || !report.getAsJsonArray("gained").isEmpty()
                            || countOf(bodyInventoryView(body, caller), DIRT) != before) {
                        throw new AssertionError("mine at " + describe(spot) + " left " + after + " and reported " + mine);
                    }
                    JsonObject block = changes.get(0).getAsJsonObject();
                    if (block.get("x").getAsInt() != spot[0] || block.get("y").getAsInt() != spot[1]
                            || block.get("z").getAsInt() != spot[2] || !DIRT.equals(stringOf(block, "before"))
                            || !after.equals(stringOf(block, "after"))) {
                        throw new AssertionError("wrong block change at " + describe(spot) + " in " + block);
                    }
                    JsonObject pickup = resultOf(callPaced(tool("entity.pickup"),
                            args("body", body, "radius", MINE_SWEEP_RADIUS), caller, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS));
                    JsonObject collected = bodyReceipt(pickup, body, "DONE");
                    if (!"NONE".equals(stringOf(pickup, "reason")) || !oneDirt(pickup.getAsJsonArray("items"))
                            || !oneDirt(collected.getAsJsonArray("gained")) || !collected.getAsJsonArray("drops").isEmpty()
                            || countOf(bodyInventoryView(body, caller), DIRT) != before + 1) {
                        throw new AssertionError("pickup did not account for exactly one dirt in the pack: " + pickup);
                    }
                    return "verified dirt to air at " + describe(spot) + ", one drop, then one inventory gain";
                });
    }

    /** The second layer of a flat world is plain dirt. It can be returned unchanged without an operator switch. */
    private static int[] dirtSample(String body, ToolCaller caller, ActorPosition at) throws Exception {
        int x = (int) Math.floor(at.x());
        int y = (int) Math.floor(at.y());
        int z = (int) Math.floor(at.z());
        for (int[] offset : MINE_SPOT_OFFSETS) {
            int[] spot = {x + offset[0], y - 2 + offset[1], z + offset[2]};
            if (!DIRT.equals(bodyBlockAt(body, caller, spot))) {
                continue;
            }
            String above = bodyBlockAt(body, caller, new int[]{spot[0], spot[1] + 1, spot[2]});
            String below = bodyBlockAt(body, caller, new int[]{spot[0], spot[1] - 1, spot[2]});
            if (Set.of("minecraft:air", "minecraft:grass_block", DIRT).contains(above)
                    && Set.of(DIRT, "minecraft:stone", "minecraft:bedrock").contains(below)) {
                return spot;
            }
        }
        throw new ToolExercises.NotApplicable("no supported, replaceable dirt beside the body");
    }

    private static void restoreDirt(String body, ToolCaller caller, int[] spot) throws Exception {
        String current = bodyBlockAt(body, caller, spot);
        if (DIRT.equals(current)) {
            return;
        }
        if (!"minecraft:air".equals(current)) {
            throw new IllegalStateException("cannot restore dirt over " + current + " at " + describe(spot));
        }
        if (countOf(bodyInventoryView(body, caller), DIRT) == 0) {
            pickup(body, caller, MINE_SWEEP_RADIUS);
        }
        JsonObject restored = callPaced(tool("entity.place"), args("body", body, "item", DIRT,
                "x", spot[0], "y", spot[1] - 1, "z", spot[2], "face", "up"),
                caller, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS);
        if (!okOf(restored) || !DIRT.equals(bodyBlockAt(body, caller, spot))) {
            throw new IllegalStateException("could not restore dirt at " + describe(spot) + ": " + shortEnvelope(restored));
        }
    }

    private static boolean oneDirt(JsonArray stacks) {
        return stacks.size() == 1 && DIRT.equals(stringOf(stacks.get(0).getAsJsonObject(), "itemId"))
                && intOf(stacks.get(0).getAsJsonObject(), "count") == 1;
    }

    private static void requireClearGround(String body, ToolCaller caller, int radius) throws Exception {
        JsonObject scan = resultOf(callPaced(tool("entity.scan"), args("body", body,
                "entities", "minecraft:item", "radius", radius, "limit", 1), caller, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS));
        if (!scan.getAsJsonArray("entities").isEmpty()) {
            throw new ToolExercises.NotApplicable("pre-existing dropped items within the pickup area");
        }
    }

    private static AcceptanceCase anEmptyPickupExplainsItself() {
        return receiptCase("ACC-RPT-2", "pickup on empty ground reports no items in range",
                (fixtures, caller, body, at) -> {
                    int radius = 2;
                    requireClearGround(body, caller, radius);
                    JsonObject pickup = resultOf(callPaced(tool("entity.pickup"), args("body", body, "radius", radius),
                            caller, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS));
                    JsonObject report = bodyReceipt(pickup, body, "NO_EFFECT");
                    if (!"NOTHING_IN_RANGE".equals(stringOf(pickup, "reason")) || !pickup.getAsJsonArray("items").isEmpty()
                            || !report.getAsJsonArray("gained").isEmpty() || report.get("changed").getAsBoolean()
                            || !carriedEntries(bodyInventoryView(body, caller)).isEmpty()) {
                        throw new AssertionError("empty pickup disagrees with the ground or inventory: " + pickup);
                    }
                    return "verified empty ground, NOTHING_IN_RANGE and an empty inventory";
                });
    }

    private static AcceptanceCase aRefusedWalkKeepsItsReceipt() {
        return receiptCase("ACC-RPT-3", "a refused walk carries the body's state back to the client",
                (fixtures, caller, body, at) -> {
                    // Crossing dimensions fails argument validation. A target in open air reaches the navigator.
                    int[] support = {(int) Math.floor(at.x()), (int) Math.floor(at.y()) + 3, (int) Math.floor(at.z())};
                    if (!"minecraft:air".equals(bodyBlockAt(body, caller, support))) {
                        throw new ToolExercises.NotApplicable("the space above the body is obstructed");
                    }
                    JsonObject answer = callPaced(tool("entity.move"), args("body", body, "mode", "walk",
                            "x", at.x(), "y", at.y() + 4, "z", at.z()),
                            caller, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS);
                    if (okOf(answer) || !"FAILED".equals(codeOf(answer))) {
                        throw new AssertionError("expected a failed walk into open air, got " + shortEnvelope(answer));
                    }
                    JsonObject report = bodyReceipt(answer, body, "REJECTED");
                    JsonObject state = report.getAsJsonObject("body");
                    if (!at.dimension().equals(stringOf(state, "dimension"))
                            || state.get("y").getAsDouble() >= at.y() + 3) {
                        throw new AssertionError("wrong final position after the refused walk: " + report);
                    }
                    return "client received the failed walk with the body's final position";
                });
    }

    private static JsonObject bodyReceipt(JsonObject payload, String body, String outcome) {
        JsonObject report = payload.getAsJsonObject("report");
        if (report == null || !"BODY".equals(stringOf(report, "subject")) || !outcome.equals(stringOf(report, "outcome"))
                || !report.has("body") || !body.equals(stringOf(report.getAsJsonObject("body"), "id"))) {
            throw new AssertionError("expected " + outcome + " receipt for " + body + ", got " + payload);
        }
        return report;
    }

    private static void releaseQuietly(EntitySpawnPort port, String bodyId) {
        try {
            port.release(LabModuleRegistration.MOD_ID, bodyId).get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // Best effort: the case that reaches here has already decided its verdict.
        }
    }

    /**
     * A capability id belongs to one module: a second declarer is refused, and the first keeps every delivery.
     *
     * <p>The bench declares the same capability under a peer module id and expects the centre to say no, naming what it
     * collided with. A silent shadow would look like a successful integration until nothing ever arrived — the worst
     * failure shape there is.</p>
     */
    private static AcceptanceCase aSecondDeclarationOfOneCapabilityIsRefused() {
        final String id = "ACC-PRO-2";
        final String title = "a capability belongs to one module: a second declarer is refused, the first keeps working";
        return AcceptanceCase.of(id, title, () -> {
            ModuleRuntimeAccess runtime = AcceptanceEnvironment.runtime();
            LabHostTrace host = AcceptanceEnvironment.host();
            if (runtime == null || host == null) {
                return AcceptanceOutcome.skip(id, title, "no module runtime in this process");
            }
            List<String> owners = new ArrayList<>();
            for (ProtocolCapabilityRegistration registration : runtime.capabilityRegistrations(
                    LabProtocolAdapter.SHARED_CAPABILITY)) {
                owners.add(registration.moduleId());
            }
            if (owners.size() != 1 || !LabProtocolAdapter.MODULE_ID.equals(owners.get(0))) {
                return AcceptanceOutcome.fail(id, title, "owners=" + owners);
            }
            String refusal = host.peerRefusal();
            if (refusal == null || !refusal.contains(LabProtocolAdapter.SHARED_CAPABILITY)) {
                return AcceptanceOutcome.fail(id, title, "the duplicate declaration was not refused: " + refusal);
            }
            int beforeSelf = host.sharedDeliveries();
            int beforePeer = host.sharedPeerDeliveries();
            host.submitShared("owner-" + System.currentTimeMillis());
            long deadline = System.currentTimeMillis() + CALL_TIMEOUT_SECONDS * 1000L;
            while (System.currentTimeMillis() < deadline && host.sharedDeliveries() == beforeSelf) {
                try {
                    Thread.sleep(20L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            int self = host.sharedDeliveries() - beforeSelf;
            int peer = host.sharedPeerDeliveries() - beforePeer;
            if (self == 1 && peer == 0) {
                return AcceptanceOutcome.pass(id, title,
                        "duplicate refused (" + refusal + "), the owner still received it");
            }
            return AcceptanceOutcome.fail(id, title, "owner deliveries=" + self + " peer deliveries=" + peer);
        });
    }

    /**
     * A topic is a channel: one module registers it, both modules subscribe, and one event reaches both.
     *
     * <p>This is the half of the centre that carries information rather than calls. The rules differ from a capability
     * on purpose — a capability belongs to one module because two answers to one question is a bug, while a topic is a
     * broadcast and every subscriber is supposed to get the event.</p>
     */
    private static AcceptanceCase aTopicReachesEverySubscriber() {
        final String id = "ACC-PRO-3";
        final String title = "a topic is registered once and an event reaches every subscriber";
        return AcceptanceCase.of(id, title, () -> {
            ModuleRuntimeAccess runtime = AcceptanceEnvironment.runtime();
            LabHostTrace host = AcceptanceEnvironment.host();
            if (runtime == null || host == null) {
                return AcceptanceOutcome.skip(id, title, "no module runtime in this process");
            }
            int beforeSelf = host.feedDeliveries();
            int beforePeer = host.feedPeerDeliveries();
            host.publishFeed("feed-" + System.currentTimeMillis());
            long deadline = System.currentTimeMillis() + CALL_TIMEOUT_SECONDS * 1000L;
            while (System.currentTimeMillis() < deadline
                    && (host.feedDeliveries() <= beforeSelf || host.feedPeerDeliveries() <= beforePeer)) {
                try {
                    Thread.sleep(20L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            int self = host.feedDeliveries() - beforeSelf;
            int peer = host.feedPeerDeliveries() - beforePeer;
            if (self == 1 && peer == 1) {
                return AcceptanceOutcome.pass(id, title, "one event, both subscribers: " + self + "/" + peer);
            }
            return AcceptanceOutcome.fail(id, title, "subscribers reached: self=" + self + " peer=" + peer);
        });
    }

    /**
     * A player-typed body walks to a destination the platform planned.
     *
     * <p>This is the whole human movement story in one case: the body is a real {@code ServerPlayer} with no client, so
     * nothing ticks it but the platform; it has no navigation of its own, so {@code entity.move} has to plan a route and
     * press the keys. A tick loop that stops driving, or a planner that answers with nodes it cannot walk, shows up here
     * as a body that never arrives.</p>
     */
    private static AcceptanceCase aHumanBodyWalksToADestination() {
        final String id = "ACC-HUM-1";
        final String title = "a player-typed body walks to a destination the platform planned";
        return AcceptanceCase.of(id, title, () -> {
            GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (pose == null || pose.dimensionId().isBlank()) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is nowhere to walk");
            }
            ToolCaller owner = ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.CONSERVATIVE);
            if (TianshuRuntimePorts.find(EntitySpawnPort.class).isEmpty()) {
                return AcceptanceOutcome.skip(id, title, "requires a local server with a body registry");
            }
            try (var fixtures = new ToolExercises.Fixtures()) {
                String bodyId = fixtures.spawnViaTool(owner, ToolSide.SERVER,
                        bodyAt("human", pose.dimensionId(), pose.x(), pose.y(), pose.z()), pose.dimensionId());
                // Any direction will do; the first one the world allows is the one this case means to walk.
                double[][] offsets = {{4, 0}, {-4, 0}, {0, 4}, {0, -4}, {4, 4}, {-4, -4}, {2, 0}, {-2, 0}, {0, 2}, {0, -2}};
                JsonObject moved = null;
                String lastRefusal = "no direction was tried";
                double targetX = pose.x();
                double targetZ = pose.z();
                for (double[] offset : offsets) {
                    targetX = pose.x() + offset[0];
                    targetZ = pose.z() + offset[1];
                    JsonObject moveArgs = new JsonObject();
                    moveArgs.addProperty("body", bodyId);
                    moveArgs.addProperty("x", targetX);
                    moveArgs.addProperty("y", pose.y());
                    moveArgs.addProperty("z", targetZ);
                    moveArgs.addProperty("mode", "walk");
                    JsonObject attempt = callOnServer(ToolId.of("minecraft", "entity.move"), moveArgs, owner);
                    if (okOf(attempt)
                            && "DONE".equals(attempt.getAsJsonObject("result").get("outcome").getAsString())) {
                        moved = attempt;
                        break;
                    }
                    lastRefusal = codeOf(attempt) + " " + detail(attempt);
                }
                if (moved == null) {
                    ActorPosition where = AcceptanceEnvironment.readServer(() -> EntityActors.resolve(bodyId)
                            .map(EntityActor::position).orElse(null));
                    // The bench cannot dig a clean patch on this side, so a spawn inside a pit is a fixture limit, not a
                    // platform failure: say so instead of failing or, worse, passing.
                    return AcceptanceOutcome.skip(id, title, "the world around the spawn offers no walkable direction: " + lastRefusal
                            + " [body at " + where + " spawned from pose " + pose.x() + "," + pose.y() + "," + pose.z()
                            + "]");
                }
                ActorPosition at = AcceptanceEnvironment.readServer(() -> EntityActors.resolve(bodyId)
                        .map(EntityActor::position).orElse(null));
                if (at == null) {
                    return AcceptanceOutcome.fail(id, title, "the body was gone after the walk");
                }
                double left = Math.sqrt(Math.pow(at.x() - targetX, 2) + Math.pow(at.z() - targetZ, 2));
                if (left > 2.0D) {
                    return AcceptanceOutcome.fail(id, title, "the walk said DONE but the body is " + left
                            + " blocks short of the target");
                }
                return AcceptanceOutcome.pass(id, title, "planned and walked " + left + " short of the target, "
                        + "driven only by platform input");
            }
        });
    }
    /**
     * Another module cannot drive a body it does not own.
     *
     * <p>The owning module can drive its body. An unrelated module must be refused.</p>
     */
    private static AcceptanceCase anotherModuleCannotDriveABodyItDoesNotOwn() {
        final String id = "ACC-BDY-7";
        final String title = "another module cannot drive a body it does not own";
        return AcceptanceCase.of(id, title, () -> {
            GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (pose == null || pose.dimensionId().isBlank()) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is no body to place");
            }
            ToolCaller owner = ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.CONSERVATIVE);
            if (TianshuRuntimePorts.find(EntitySpawnPort.class).isEmpty()) {
                return AcceptanceOutcome.skip(id, title, "requires a local server with a body registry");
            }
            try (var fixtures = new ToolExercises.Fixtures()) {
                String bodyId = fixtures.spawnViaTool(owner, ToolSide.SERVER,
                        bodyAt(DECLARED_BODY_TYPE, pose.dimensionId(), pose.x(), pose.y() + 1.0D, pose.z()),
                        pose.dimensionId());
                // The ownership rule itself, asked directly: a tool call would first have to pass visibility, which is
                // a different rule, and testing one rule through another is how a case starts asserting the wrong thing.
                Optional<ToolException> stranger = AcceptanceEnvironment.readServer(() -> EntityActors.checkAccess(
                        ToolCaller.agent("unrelated.module", false, ToolAutonomy.CONSERVATIVE), bodyId));
                if (stranger.isEmpty()) {
                    return AcceptanceOutcome.fail(id, title, "an unrelated module was allowed to drive " + bodyId);
                }
                if (!stranger.get().getMessage().startsWith(BodyFailure.CONTROLLER_MISMATCH.id())) {
                    return AcceptanceOutcome.fail(id, title, "the refusal named something else: "
                            + stranger.get().getMessage());
                }
                Optional<ToolException> own = AcceptanceEnvironment.readServer(() -> EntityActors.checkAccess(owner, bodyId));
                if (own.isPresent()) {
                    return AcceptanceOutcome.fail(id, title, "the owner was refused its own body: "
                            + own.get().getMessage());
                }
                return AcceptanceOutcome.pass(id, title, "the owner drives " + bodyId
                        + " and an unrelated module gets body.controller.mismatch");
            }
        });
    }

    /**
     * A module brings a body of the type it declared into the world, and takes it out again.
     *
     * <p>This is the whole outside-module story for entities in one case: the type comes from the module's own
     * {@code body_types.json}, the spawn goes through the server port, the record is the platform's, and only the module
     * that asked for it may release it. Needs the authoritative side, so a client connected to a server skips it.</p>
     */
    /**
     * A declared body starts with the hit points its declaration asked for.
     *
     * <p>Two declarations are spawned side by side: one names no health and must land on the player default, the other
     * asks for forty and must actually have forty. Reading the vanilla attribute is the point — a number the platform
     * keeps to itself would not survive damage, healing or death.</p>
     */
    private static AcceptanceCase aDeclaredBodyStartsWithItsDeclaredHealth() {
        final String id = "ACC-ENT-5";
        final String title = "a declared body starts with the hit points its declaration asked for";
        return AcceptanceCase.of(id, title, () -> {
            EntitySpawnPort port = TianshuRuntimePorts.find(EntitySpawnPort.class).orElse(null);
            if (port == null) {
                return AcceptanceOutcome.skip(id, title,
                        "no spawn port on this side: the port belongs to the authoritative side of a session");
            }
            GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (pose == null || pose.dimensionId().isBlank()) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is nowhere to put a body");
            }
            EntityActor plain = null;
            EntityActor heavy = null;
            try {
                plain = port.spawn(LabModuleRegistration.MOD_ID, DECLARED_BODY_TYPE,
                                new ActorPosition(pose.dimensionId(), pose.x() + 1.0D, pose.y() + 1.0D, pose.z()))
                        .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                heavy = port.spawn(LabModuleRegistration.MOD_ID, DECLARED_HEAVY_TYPE,
                                new ActorPosition(pose.dimensionId(), pose.x() - 1.0D, pose.y() + 1.0D, pose.z()))
                        .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                ActorStatusPort status = TianshuRuntimePorts.find(ActorStatusPort.class).orElseThrow();
                ActorStatus defaulted = status.status(ActorRef.body(plain.id(), ToolCaller.mod(LabModuleRegistration.MOD_ID)))
                        .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                ActorStatus declared = status.status(ActorRef.body(heavy.id(), ToolCaller.mod(LabModuleRegistration.MOD_ID)))
                        .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                if (!defaulted.read() || Math.abs(defaulted.maxHealth() - 20.0F) > 0.01F) {
                    return AcceptanceOutcome.fail(id, title,
                            "a declaration that names no health must land on 20, got " + defaulted.maxHealth());
                }
                if (!declared.read() || Math.abs(declared.maxHealth() - 40.0F) > 0.01F
                        || Math.abs(declared.health() - 40.0F) > 0.01F) {
                    return AcceptanceOutcome.fail(id, title, "a declaration asking for 40 answered "
                            + declared.health() + "/" + declared.maxHealth());
                }
                return AcceptanceOutcome.pass(id, title, "declared 40/40 and default 20/20, read from the carrier's "
                        + "health attribute");
            } catch (Exception refused) {
                return AcceptanceOutcome.fail(id, title, "the spawn or read was refused: " + reasonOf(refused));
            } finally {
                for (EntityActor actor : new EntityActor[]{plain, heavy}) {
                    if (actor != null) {
                        try {
                            port.release(LabModuleRegistration.MOD_ID, actor.id())
                                    .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                        } catch (Exception ignored) {
                            // The assertion above is the answer; a stuck cleanup only means the bench retries next run.
                        }
                    }
                }
            }
        });
    }
    private static AcceptanceCase aModuleSpawnsAndReleasesTheTypeItDeclared() {
        final String id = "ACC-ENT-2";
        final String title = "a module spawns a body of the type it declared and releases it again";
        return AcceptanceCase.of(id, title, () -> {
            EntitySpawnPort port = TianshuRuntimePorts.find(EntitySpawnPort.class).orElse(null);
            if (port == null) {
                return AcceptanceOutcome.skip(id, title,
                        "no spawn port on this side: the port belongs to the authoritative side of a session");
            }
            GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (pose == null || pose.dimensionId().isBlank()) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is nowhere to put a body");
            }
            EntityActor actor;
            try {
                actor = port.spawn(LabModuleRegistration.MOD_ID, DECLARED_BODY_TYPE,
                        new ActorPosition(pose.dimensionId(), pose.x(), pose.y() + 1.0D, pose.z()))
                        .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (Exception refused) {
                return AcceptanceOutcome.fail(id, title, "the spawn was refused: " + reasonOf(refused));
            }
            try {
                if (!LabModuleRegistration.MOD_ID.equals(actor.ownerModule())) {
                    return AcceptanceOutcome.fail(id, title,
                            "the body was attributed to '" + actor.ownerModule() + "' instead of the asking module");
                }
                if (AcceptanceEnvironment.readServer(() -> EntityActors.resolve(actor.id()).isEmpty())) {
                    return AcceptanceOutcome.fail(id, title,
                            "the spawned body is not resolvable through the provider registry");
                }
                // Ownership is the rule, not a convention: another module naming this id must be refused.
                String foreign = releaseRefusal(port, LabModuleRegistration.MOD_ID + ".intruder", actor.id());
                if (foreign == null || !foreign.contains(BodyFailure.CONTROLLER_MISMATCH.id())) {
                    return AcceptanceOutcome.fail(id, title,
                            "a foreign module's release was not refused with " + BodyFailure.CONTROLLER_MISMATCH.id()
                                    + ": " + foreign);
                }
                port.release(LabModuleRegistration.MOD_ID, actor.id()).get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                if (AcceptanceEnvironment.readServer(() -> EntityActors.resolve(actor.id()).isPresent())) {
                    return AcceptanceOutcome.fail(id, title, "the released body is still resolvable");
                }
                return AcceptanceOutcome.pass(id, title,
                        "spawned a declared type, refused a foreign release, released its own");
            } finally {
                // A failing assertion above must not leave the carrier behind for the next run to stumble over.
                releaseRefusal(port, LabModuleRegistration.MOD_ID, actor.id());
            }
        });
    }

    /** The refusal message of one release attempt, or null when it was allowed (in which case it already happened). */
    private static String releaseRefusal(EntitySpawnPort port, String moduleId, String bodyId) {
        try {
            port.release(moduleId, bodyId).get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return null;
        } catch (Exception refused) {
            return reasonOf(refused);
        }
    }

    private static String reasonOf(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return String.valueOf(cause.getMessage());
    }

    /**
     * A body tool refuses a body that was never registered, and the registered body's port never runs.
     *
     * <p>The slot the caller is resolved against is the real local player (the platform rewrites client-side callers
     * to that identity), so a case that invented a commandable name would be testing the harness rather than the
     * platform. What can be observed exactly is the resolve step: an unknown body id is refused before any port runs.</p>
     */
    private static AcceptanceCase aBodyRefusesAnUnregisteredBody() {
        final String id = "ACC-BDY-4";
        final String title = "a body tool refuses a body that was never registered, and no port runs";
        return AcceptanceCase.of(id, title, () -> {
            String owner = localPlayerId();
            if (owner == null) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is no player to drive a body");
            }
            if (!offered(ToolId.of("minecraft", "entity.look"))) {
                return notOfferedHere(id, title, ToolId.of("minecraft", "entity.look"));
            }
            AcceptanceBodies bodies = new AcceptanceBodies(owner);
            Runnable unregister = EntityActors.register(bodies);
            try {
                JsonObject args = new JsonObject();
                args.addProperty("body", "lab:never-registered");
                args.addProperty("x", 10);
                args.addProperty("y", 64);
                args.addProperty("z", 10);
                JsonObject envelope = callEnabled(ToolId.of("minecraft", "entity.look"), args,
                        ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL));
                boolean refused = envelope.has("ok") && !envelope.get("ok").getAsBoolean();
                boolean nothingHappened = bodies.looks().isEmpty();
                if (refused && nothingHappened) {
                    return AcceptanceOutcome.pass(id, title, "refused with " + codeOf(envelope)
                            + ", and the registered body's port never ran");
                }
                return AcceptanceOutcome.fail(id, title, "refused=" + refused + " code=" + codeOf(envelope)
                        + " portRan=" + !nothingHappened);
            } finally {
                unregister.run();
            }
        });
    }

    /**
     * The adapter took the body-type declarations during the loader's registration pass.
     *
     * <p>The bench ships {@code META-INF/tianshu/body_types.json} itself, so a run in a development client proves the
     * whole path: the file was found inside a module jar, parsed, and drained before the window closed. A declaration
     * left over here would mean the adapter scanned too late — and the type would simply never exist.</p>
     */
    private static AcceptanceCase theAdapterTakesTheBodyTypeDeclarationsAtStartup() {
        final String id = "ACC-ENT-1";
        final String title = "the adapter takes the body-type declarations during the registration pass";
        return AcceptanceCase.of(id, title, () -> {
            boolean closed = com.rheinmetal.tianshu.api.entity.EntityTypes.closed();
            List<com.rheinmetal.tianshu.api.entity.EntityTypeSpec> taken =
                    com.rheinmetal.tianshu.api.entity.EntityTypes.drainedForTests();
            int pending = com.rheinmetal.tianshu.api.entity.EntityTypes.declared().size();
            boolean scannedThisJar = taken.stream()
                    .anyMatch(spec -> spec.name().equals("acceptance_orb"));
            if (!closed) {
                return AcceptanceOutcome.fail(id, title,
                        "the adapter never drained the declarations, so no declared type can exist");
            }
            if (scannedThisJar && pending == 0) {
                return AcceptanceOutcome.pass(id, title,
                        "the bench's own declaration was read from its jar and registered ("
                                + taken.size() + " taken)");
            }
            return AcceptanceOutcome.fail(id, title, "scannedThisJar=" + scannedThisJar
                    + " pending=" + pending
                    + " taken=" + taken.stream().map(com.rheinmetal.tianshu.api.entity.EntityTypeSpec::id).toList());
        });
    }

    /**
     * A cheat-grade action travels to the server and comes back executed.
     *
     * <p>The whole chain is under test here: the tool, the action channel, the server ceiling, the operator check, the
     * adapter's own handler and the envelope mapping. The action chosen is harmless when it runs — experience is
     * changed by zero levels.</p>
     */
    private static AcceptanceCase anActionReachesTheServerAndComesBackExecuted() {
        final String id = "ACC-ACT-1";
        final String title = "a cheat-grade action reaches the server and comes back executed";
        return AcceptanceCase.of(id, title, () -> {
            String owner = localPlayerId();
            if (owner == null) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is no server component");
            }
            ToolId action = ToolId.of("minecraft", "server.xp");
            if (!offered(action)) {
                return notOfferedHere(id, title, action);
            }
            JsonObject args = new JsonObject();
            args.addProperty("levels", 0);
            JsonObject envelope = callEnabled(action, args,
                    ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL));
            String code = codeOf(envelope);
            if (envelope.has("ok") && envelope.get("ok").getAsBoolean()) {
                return AcceptanceOutcome.pass(id, title, "the server executed the action: " + detail(envelope));
            }
            if ("DISABLED".equals(code)) {
                return AcceptanceOutcome.skip(id, title,
                        "the server has the xp switch off or a ceiling below full, so the action was refused");
            }
            if ("NO_PERMISSION".equals(code)) {
                return AcceptanceOutcome.skip(id, title,
                        "the action was refused as NO_PERMISSION: " + detail(envelope));
            }
            return AcceptanceOutcome.fail(id, title, "the action did not reach the server: " + code
                    + " " + detail(envelope));
        });
    }

    /** The server's switch is the authority: an action it announces as off is refused before it runs. */
    private static AcceptanceCase anActionIsRefusedByTheServerSwitchWhenItsOff() {
        final String id = "ACC-ACT-2";
        final String title = "an action whose server switch is off is refused by the server";
        return AcceptanceCase.of(id, title, () -> {
            String owner = localPlayerId();
            if (owner == null) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is no server component");
            }
            ToolId action = ToolId.of("minecraft", "server.teleport");
            if (!offered(action)) {
                return notOfferedHere(id, title, action);
            }
            JsonObject args = new JsonObject();
            args.addProperty("x", 0.0);
            args.addProperty("y", 64.0);
            args.addProperty("z", 0.0);
            JsonObject envelope = callEnabled(action, args,
                    ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL));
            String code = codeOf(envelope);
            if ("DISABLED".equals(code)) {
                return AcceptanceOutcome.pass(id, title, "refused with DISABLED naming the server switch");
            }
            if (envelope.has("ok") && envelope.get("ok").getAsBoolean()) {
                return AcceptanceOutcome.skip(id, title,
                        "the server has teleport switched on, so the off path is not observable");
            }
            if ("NO_PERMISSION".equals(code)) {
                return AcceptanceOutcome.skip(id, title,
                        "the action was refused as NO_PERMISSION: " + detail(envelope));
            }
            return AcceptanceOutcome.fail(id, title, "expected DISABLED, got " + code + " " + detail(envelope));
        });
    }

    /** Arguments the server rejects come back as INVALID_ARGS, not as a generic failure. */
    private static AcceptanceCase anActionWithBadArgumentsIsRefusedByTheServerSideValidation() {
        final String id = "ACC-ACT-3";
        final String title = "an action with an unusable argument is refused as INVALID_ARGS";
        return AcceptanceCase.of(id, title, () -> {
            String owner = localPlayerId();
            if (owner == null) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is no server component");
            }
            ToolId action = ToolId.of("minecraft", "server.setblock");
            if (!offered(action)) {
                return notOfferedHere(id, title, action);
            }
            JsonObject args = new JsonObject();
            args.addProperty("x", 0);
            args.addProperty("y", 64);
            args.addProperty("z", 0);
            args.addProperty("block", "tianshu:no_such_block");
            JsonObject envelope = callEnabled(action, args,
                    ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL));
            String code = codeOf(envelope);
            if ("INVALID_ARGS".equals(code)) {
                return AcceptanceOutcome.pass(id, title, "the server refused the unknown block id");
            }
            if ("DISABLED".equals(code)) {
                return AcceptanceOutcome.skip(id, title, "the server has the setblock switch off");
            }
            if ("NO_PERMISSION".equals(code)) {
                return AcceptanceOutcome.skip(id, title,
                        "the action was refused as NO_PERMISSION: " + detail(envelope));
            }
            return AcceptanceOutcome.fail(id, title, "expected INVALID_ARGS, got " + code + " " + detail(envelope));
        });
    }

    /** Builds a call's arguments from name/value pairs; numbers and strings both go through here. */
    private static JsonObject args(Object... pairs) {
        JsonObject args = new JsonObject();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            String name = String.valueOf(pairs[i]);
            Object value = pairs[i + 1];
            if (value instanceof Number number) {
                args.addProperty(name, number);
            } else {
                args.addProperty(name, String.valueOf(value));
            }
        }
        return args;
    }

    /**
     * Every whitelisted server action answers for itself.
     *
     * <p>Three call-outs already cover the chain once each — executed, refused by the switch, refused by the server's
     * own validation. The other eleven executors are their own code, and an executor that was renamed, dropped or
     * never wired answers here as UNKNOWN or FAILED instead of passing because nobody asked it anything.</p>
     */
    private static AcceptanceCase everyServerActionAnswersForItself() {
        final String id = "ACC-ACT-4";
        final String title = "every server action either runs or is refused by its own gate";
        return AcceptanceCase.of(id, title, () -> {
            if (localPlayerId() == null) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is no server component");
            }
            // Below the full tier no cheat-grade action may even be attempted, so there is nothing to observe here:
            // every action would answer the same NO_PERMISSION before its own switch or validator saw it.
            if (!offered(ToolId.of("minecraft", "server.teleport"))) {
                return notOfferedHere(id, title, ToolId.of("minecraft", "server.teleport"));
            }
            ToolAutonomy ceiling = TianshuRuntimePorts
                    .find(com.rheinmetal.tianshu.api.tool.ServerAutonomyCeiling.class)
                    .map(com.rheinmetal.tianshu.api.tool.ServerAutonomyCeiling::max)
                    .orElse(ToolAutonomy.FULL);
            if (!ceiling.permits(ToolAutonomy.FULL)) {
                return AcceptanceOutcome.skip(id, title,
                        "the server ceiling is " + ceiling + ", so no cheat-grade action can be attempted");
            }
            java.util.LinkedHashMap<String, JsonObject> samples = new java.util.LinkedHashMap<>();
            samples.put("server.teleport", args("x", 0, "y", 70, "z", 0));
            samples.put("server.weather", args("weather", "clear"));
            samples.put("server.time", args("time", "day"));
            samples.put("server.give", args("item", "minecraft:stone", "count", 1));
            samples.put("server.spawn_entity", args("type", "minecraft:pig", "count", 1));
            samples.put("server.broadcast", args("text", "tianshu acceptance"));
            samples.put("server.gamemode", args("value", "creative"));
            samples.put("server.effect", args("effect", "minecraft:speed", "seconds", 1, "amplifier", 0));
            samples.put("server.xp", args("levels", 0));
            samples.put("server.setblock", args("x", 0, "y", 70, "z", 0, "block", "minecraft:air"));
            samples.put("server.kill", args("id", "00000000-0000-0000-0000-000000000000"));
            samples.put("server.enchant", args("enchantment", "minecraft:sharpness", "level", 1));
            samples.put("server.difficulty", args("value", "normal"));
            samples.put("server.gamerule", args("rule", "doDaylightCycle", "value", "true"));

            List<String> unexpected = new ArrayList<>();
            int executed = 0;
            int refused = 0;
            for (Map.Entry<String, JsonObject> sample : samples.entrySet()) {
                JsonObject envelope = callEnabled(ToolId.of("minecraft", sample.getKey()), sample.getValue(),
                        ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL));
                String code = codeOf(envelope);
                if (envelope.has("ok") && envelope.get("ok").getAsBoolean()) {
                    executed++;
                } else if ("DISABLED".equals(code) || "INVALID_ARGS".equals(code)
                        || "NO_PERMISSION".equals(code)) {
                    // Its own switch, its own validator, or the operator gate in front of all of them: each is the
                    // action answering for itself. Which one it is depends on the session's posture - a default
                    // install has the switches off, an operator session has them on and the caller still has to be
                    // an operator - so the case asks only that the answer comes from the action, not from a gap.
                    refused++;
                } else {
                    unexpected.add(sample.getKey() + " -> " + code + " " + detail(envelope));
                }
            }
            if (!unexpected.isEmpty()) {
                return AcceptanceOutcome.fail(id, title, "these actions did not answer for themselves: " + unexpected);
            }
            return AcceptanceOutcome.pass(id, title,
                    executed + " executed, " + refused + " refused by their own switch or validator");
        });
    }

    /**
     * Every registered tool answers an envelope when called with nothing.
     *
     * <p>A behavioural case proves one tool; this one proves the wiring for all of them at once: registered, visible
     * to a caller that may see everything, dispatched, validated and answered. A tool that throws, hangs, or sits in
     * the catalogue while missing from the registry shows up here and nowhere else.</p>
     *
     * <p>Workflows are skipped on purpose: calling one runs its steps, and a sweep must not mine the world twice.</p>
     */
    private static AcceptanceCase everyToolAnswersAnEnvelope() {
        final String id = "ACC-ALL-1";
        final String title = "every registered tool answers an envelope, with no throw and no hang";
        return AcceptanceCase.of(id, title, () -> {
            ToolCaller caller = ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL);
            List<String> silent = new ArrayList<>();
            List<String> exploded = new ArrayList<>();
            List<String> swept = new ArrayList<>();
            int answered = 0;
            int executed = 0;
            for (var descriptor : CapabilityCatalog.snapshot().descriptors()) {
                if (!descriptor.kind().isTool()) {
                    continue;
                }
                String tool = descriptor.id().toString();
                swept.add(tool);
                JsonObject envelope;
                try {
                    envelope = TianshuTools.callJson(ToolId.parse(tool), new JsonObject(), caller, ToolSide.CLIENT)
                            .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                } catch (java.util.concurrent.TimeoutException hang) {
                    silent.add(tool + " (no answer in " + CALL_TIMEOUT_SECONDS + "s)");
                    continue;
                } catch (Exception thrown) {
                    exploded.add(tool + " -> " + thrown.getClass().getSimpleName() + ": " + thrown.getMessage());
                    continue;
                }
                if (envelope == null || !envelope.has("ok")) {
                    exploded.add(tool + " -> not an envelope: " + envelope);
                    continue;
                }
                if (envelope.get("ok").getAsBoolean()) {
                    executed++;
                } else if ("UNKNOWN_TOOL".equals(codeOf(envelope))) {
                    silent.add(tool + " -> listed but not registered");
                    continue;
                }
                answered++;
            }
            if (!silent.isEmpty() || !exploded.isEmpty()) {
                return AcceptanceOutcome.fail(id, title, "silent=" + silent + " exploded=" + exploded);
            }
            return AcceptanceOutcome.pass(id, title,
                    answered + " tools answered (" + executed + " executed, " + (answered - executed) + " refused): "
                            + swept);
        });
    }

    /**
     * Each server action answers to its own switch and to nobody else's.
     *
     * <p>The all-on and all-off runs only prove the two ends. This one walks the middle: open one action at a time and
     * check that exactly that action stops reporting {@code DISABLED}. One switch driving the whole family, or a tool
     * wired to the wrong switch, fails here and passes both end-state runs.</p>
     *
     * <p>The switch itself is the server's own config value; what this exercises is the gate those switches drive,
     * one tool at a time.</p>
     */
    private static AcceptanceCase eachActionAnswersToItsOwnSwitch() {
        final String id = "ACC-ACT-5";
        final String title = "each server action follows its own switch and no other";
        final List<String> actions = List.of("server.give", "server.teleport", "server.time", "server.weather",
                "server.spawn_entity", "server.broadcast", "server.gamemode", "server.effect", "server.xp",
                "server.setblock", "server.kill", "server.enchant", "server.difficulty", "server.gamerule");
        return AcceptanceCase.of(id, title, () -> {
            // Only the actions this side was actually offered have a switch to walk. A server below the FULL tier
            // names none of them, and flipping a switch on a tool that is not here would throw.
            List<String> offeredActions = new ArrayList<>();
            for (String action : actions) {
                if (offered(ToolId.parse("minecraft:" + action))) {
                    offeredActions.add(action);
                }
            }
            if (offeredActions.isEmpty()) {
                return notOfferedHere(id, title, ToolId.of("minecraft", "server.give"));
            }
            ToolCaller caller = ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL);
            TianshuTools.clearRateLimits();
            java.util.Map<String, Boolean> wasEnabled = new java.util.LinkedHashMap<>();
            for (String action : offeredActions) {
                wasEnabled.put(action, !"DISABLED".equals(
                        codeOf(call(ToolId.parse("minecraft:" + action), new JsonObject(), caller))));
            }
            List<String> wrong = new ArrayList<>();
            try {
                for (String target : actions) {
                    offeredActions.forEach(action -> TianshuTools.setEnabled(ToolId.parse("minecraft:" + action),
                            action.equals(target)));
                    for (String action : offeredActions) {
                        boolean disabled = "DISABLED".equals(
                                codeOf(call(ToolId.parse("minecraft:" + action), new JsonObject(), caller)));
                        if (disabled != !action.equals(target)) {
                            wrong.add(target + " on -> " + action + (disabled ? " still DISABLED" : " also open"));
                        }
                    }
                }
            } finally {
                wasEnabled.forEach((action, enabled) ->
                        TianshuTools.setEnabled(ToolId.parse("minecraft:" + action), enabled));
            }
            if (!wrong.isEmpty()) {
                return AcceptanceOutcome.fail(id, title, wrong.toString());
            }
            return AcceptanceOutcome.pass(id, title, actions.size() + " switches, each open only its own action");
        });
    }

    /** How long a reloaded body has to show up before the case calls it missing, and how often it looks. */
    private static final long RELOAD_WAIT_MILLIS = 15_000L;
    private static final long RELOAD_POLL_MILLIS = 250L;

    /**
     * A module's body is still there after the world has been saved and loaded again.
     *
     * <p>A save and reload cannot happen inside one run, so this is a procedure the operator drives:
     * {@code =persist} spawns a body and records it, the world is saved, {@code =persist-check} opens the same world
     * and looks for it. Nothing else runs the procedure, because the record would otherwise be read by an unrelated
     * later run — a body in one world is not evidence about another, and a marker that outlives its run turns that
     * mismatch into a false failure.</p>
     *
     * <p>The carrier is a world entity and comes back with its chunk, which can be after this case starts, so the
     * second run waits for it instead of looking once: not-attached-yet and lost are different answers, and only the
     * second one is a failure. The marker survives a failure for the same reason — a lost marker turns the next
     * attempt into a skip.</p>
     */
    private static AcceptanceCase aBodyComesBackAfterTheWorldReloads() {
        final String id = "ACC-BDY-8";
        final String title = "a module's body is still there after the world is saved and reloaded";
        return AcceptanceCase.of(id, title, () -> {
            String mode = String.valueOf(System.getProperty("tianshu.lab.acceptance", "")).trim().toLowerCase(
                    java.util.Locale.ROOT);
            try {
                if (mode.equals("persist-check")) {
                    String bodyId = PersistedBody.recorded().orElseThrow(() -> new IOException(
                            "Missing body marker: run persist and save the world before persist-check"));
                    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RELOAD_WAIT_MILLIS);
                    while (!AcceptanceEnvironment.readServer(() -> EntityActors.resolve(bodyId).isPresent())) {
                        if (System.nanoTime() >= deadline) {
                            return AcceptanceOutcome.fail(id, title, "timed out waiting for carrier " + bodyId);
                        }
                        Thread.sleep(RELOAD_POLL_MILLIS);
                    }
                    BodyController owner = reloadController();
                    verifyReloadHeading(bodyId, owner);
                    verifyReloadController(bodyId, owner);
                    TianshuRuntimePorts.find(EntitySpawnPort.class).orElseThrow()
                            .release(owner, bodyId).get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    PersistedBody.forget();
                    return AcceptanceOutcome.pass(id, title, "original carrier " + bodyId + " retained its rotation and requesting module/player");
                }
                if (!mode.equals("persist")) {
                    return AcceptanceOutcome.skip(id, title,
                            "a save and reload is a two-run procedure: run with =persist, save the world, then"
                                    + " run with =persist-check");
                }
                EntitySpawnPort port = TianshuRuntimePorts.find(EntitySpawnPort.class).orElse(null);
                if (port == null) {
                    return AcceptanceOutcome.skip(id, title,
                            "no spawn port on this side: the port belongs to the authoritative side of a session");
                }
                GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
                if (pose == null || pose.dimensionId().isBlank()) {
                    return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is nowhere to put a body");
                }
                BodyController owner = reloadController();
                EntityActor actor = port.spawn(owner, DECLARED_BODY_TYPE,
                                new ActorPosition(pose.dimensionId(), pose.x(), pose.y() + 1.0D, pose.z()))
                        .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                try {
                    verifyReloadController(actor.id(), owner);
                    verifyReloadHeading(actor.id(), owner);
                    PersistedBody.remember(actor.id());
                } catch (Exception failure) {
                    try {
                        port.release(owner, actor.id()).get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    } catch (Exception cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                    throw failure;
                }
                return AcceptanceOutcome.skip(id, title, "spawned " + actor.id() + " in " + pose.dimensionId()
                        + "; save the world, then run again with =persist-check");
            } catch (Exception failed) {
                return AcceptanceOutcome.fail(id, title, reasonOf(failed));
            }
        });
    }

    private static BodyController reloadController() {
        String player = AcceptanceEnvironment.readGame(ClientGameContextPort::playerId);
        return new BodyController(LabModuleRegistration.MOD_ID, java.util.UUID.fromString(player));
    }

    private static void verifyReloadController(String bodyId, BodyController expected) throws Exception {
        ActorPosition here = AcceptanceEnvironment.readServer(() -> {
            EntityActor actor = EntityActors.resolve(bodyId).orElseThrow();
            if (!bodyId.equals(actor.id()) || !expected.moduleId().equals(actor.ownerModule())
                    || !expected.playerId().equals(actor.ownerPlayer())) {
                throw new IllegalStateException("carrier controller or UUID differs after attachment");
            }
            return actor.position();
        });
        var target = new ActorPosition(here.dimension(), here.x() + 8, here.y(), here.z());
        String player = expected.playerId().toString();
        var other = ToolCaller.mod(expected.moduleId() + ".intruder").actingFor(player);
        try {
            EntityActors.actions(ActorRef.body(bodyId, other)).look(target).get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            throw new IllegalStateException("another module drove the reloaded body");
        } catch (java.util.concurrent.ExecutionException denied) {
            if (!(denied.getCause() instanceof BodyToolException error)
                    || error.reason() != BodyFailure.CONTROLLER_MISMATCH) {
                throw denied;
            }
        }
        var caller = ToolCaller.mod(expected.moduleId()).actingFor(player);
        var look = EntityActors.actions(ActorRef.body(bodyId, caller)).look(target)
                .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (look.outcome() != ActionOutcome.DONE) {
            throw new IllegalStateException("unable to turn the carrier: " + look);
        }
    }

    private static void verifyReloadHeading(String bodyId, BodyController owner) throws Exception {
        ActorStatus status = TianshuRuntimePorts.find(ActorStatusPort.class).orElseThrow()
                .status(ActorRef.body(bodyId, ToolCaller.mod(owner.moduleId()).actingFor(owner.playerId().toString()))).get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (!status.read() || !Float.isFinite(status.yaw()) || Math.abs(Math.IEEEremainder(status.yaw() + 90, 360)) > 1) {
            throw new IllegalStateException("expected original east-facing carrier " + bodyId + ", got " + status);
        }
    }

    /**
     * An agent in a player's session drives a body across the wire.
     *
     * <p>The model runs on the client; the body belongs to the server. This case is the crossing the platform has to
     * support for that: the call goes over the tool channel with the agent's module id, the server pairs it with the
     * player on the connection, and the ownership rule decides — no model and no key ever reach the server.</p>
     */
    private static AcceptanceCase anAgentInAPlayersSessionDrivesABody() {
        final String id = "ACC-XEN-2";
        final String title = "an agent in a player's session drives a body across the wire";
        return AcceptanceCase.of(id, title, () -> {
            GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (pose == null || pose.dimensionId().isBlank()) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is nowhere to put a body");
            }
            ToolCaller caller = ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.CONSERVATIVE);
            if (!TianshuTools.serverAvailable() && !LabModule.requiresServerCatalogue()) {
                return AcceptanceOutcome.skip(id, title, "requires a Ferry server");
            }
            try (var fixtures = new ToolExercises.Fixtures()) {
                String bodyId = fixtures.spawnViaTool(caller, ToolSide.CLIENT,
                        bodyAt(DECLARED_BODY_TYPE, pose.dimensionId(), pose.x(), pose.y() + 1.0D, pose.z()),
                        pose.dimensionId());
                JsonObject status = call(ToolId.of("minecraft", "entity.status"), args("body", bodyId), caller);
                if (!okOf(status)) {
                    return AcceptanceOutcome.fail(id, title, "the agent could not read its own body's status: "
                            + codeOf(status) + " " + detail(status));
                }
                int x = (int) Math.floor(pose.x());
                int z = (int) Math.floor(pose.z());
                int[] solid = ToolExercises.solidNear(caller, x, (int) Math.floor(pose.y()), z);
                if (solid == null) {
                    return AcceptanceOutcome.skip(id, title, "no solid block is within reach of the player to read");
                }
                x = solid[0];
                int y = solid[1];
                z = solid[2];
                JsonObject blockArgs = new JsonObject();
                blockArgs.addProperty("x", x);
                blockArgs.addProperty("y", y);
                blockArgs.addProperty("z", z);
                JsonObject playerBlock = call(ToolId.of("minecraft", "block.inspect"), blockArgs, caller);
                if (!okOf(playerBlock)) {
                    return AcceptanceOutcome.fail(id, title, "block.inspect refused the position: "
                            + codeOf(playerBlock) + " " + detail(playerBlock));
                }
                JsonObject bodyBlockArgs = new JsonObject();
                bodyBlockArgs.addProperty("body", bodyId);
                bodyBlockArgs.addProperty("x", x);
                bodyBlockArgs.addProperty("y", y);
                bodyBlockArgs.addProperty("z", z);
                JsonObject bodyBlock = call(ToolId.of("minecraft", "entity.block.inspect"), bodyBlockArgs, caller);
                if (!okOf(bodyBlock)) {
                    return AcceptanceOutcome.fail(id, title, "the agent could not drive its own body: "
                            + codeOf(bodyBlock) + " " + detail(bodyBlock));
                }
                String seen = blockIdOf(bodyBlock);
                if (!seen.equals(blockIdOf(playerBlock))) {
                    return AcceptanceOutcome.fail(id, title, "the body read a different block than the player: "
                            + seen + " vs " + blockIdOf(playerBlock));
                }
                return AcceptanceOutcome.pass(id, title, "the agent drove body " + bodyId + " over the wire and both"
                        + " sides read " + seen);
            }
        });
    }

    /** The world and the player's inventory answer with the values the session actually has. */
    private static AcceptanceCase theSessionDescribesItself() {
        final String id = "ACC-INS-2";
        final String title = "world.info and inventory.inspect describe the live session";
        return AcceptanceCase.of(id, title, () -> {
            GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (pose == null || pose.dimensionId().isBlank()) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded");
            }
            ToolCaller caller = ToolCaller.player(localPlayerId() == null ? "lab" : localPlayerId(), true);
            JsonObject world = call(ToolId.of("minecraft", "world.info"), new JsonObject(), caller);
            if (!okOf(world)) {
                return AcceptanceOutcome.fail(id, title, "world.info was refused: " + codeOf(world)
                        + " " + detail(world));
            }
            JsonObject info = world.getAsJsonObject("result");
            String dimension = info.has("dimension") ? info.get("dimension").getAsString() : "";
            if (!dimension.equals(pose.dimensionId())) {
                return AcceptanceOutcome.fail(id, title, "world.info named " + dimension + " but the player is in "
                        + pose.dimensionId());
            }
            if (!info.has("weather") || info.get("weather").getAsString().isBlank()) {
                return AcceptanceOutcome.fail(id, title, "world.info answered without weather: " + shortEnvelope(world));
            }
            JsonObject inventory = call(ToolId.of("minecraft", "inventory.inspect"), new JsonObject(), caller);
            if (!okOf(inventory)) {
                return AcceptanceOutcome.fail(id, title, "inventory.inspect was refused: " + codeOf(inventory)
                        + " " + detail(inventory));
            }
            JsonObject read = inventory.getAsJsonObject("result");
            if (!read.has("hotbar") || !read.has("backpack") || !read.has("equipment")) {
                return AcceptanceOutcome.fail(id, title,
                        "inventory.inspect answered without hotbar, backpack and equipment: "
                                + shortEnvelope(inventory));
            }
            return AcceptanceOutcome.pass(id, title, "world " + dimension + " (" + info.get("weather").getAsString()
                    + "), inventory with " + carriedEntries(read).size() + " carried slots and "
                    + read.getAsJsonArray("equipment").size() + " worn items");
        });
    }

    /** An item is read by its slot, and the reading names the same item the inventory reported there. */
    private static AcceptanceCase anItemCanBeReadBySlot() {
        final String id = "ACC-INS-3";
        final String title = "an item is read by the slot it sits in";
        return AcceptanceCase.of(id, title, () -> {
            ToolCaller caller = ToolCaller.player(localPlayerId() == null ? "lab" : localPlayerId(), true);
            JsonObject inventory = call(ToolId.of("minecraft", "inventory.inspect"), new JsonObject(), caller);
            if (!okOf(inventory)) {
                return AcceptanceOutcome.fail(id, title, "inventory.inspect was refused: " + codeOf(inventory)
                        + " " + detail(inventory));
            }
            var slots = carriedEntries(inventory.getAsJsonObject("result"));
            if (slots == null || slots.isEmpty()) {
                return AcceptanceOutcome.skip(id, title, "the player carries nothing, so there is no slot to read");
            }
            JsonObject first = slots.get(0).getAsJsonObject();
            int slot = first.getAsJsonObject("at").get("index").getAsInt();
            String expected = first.get("itemId").getAsString();
            JsonObject item = call(ToolId.of("minecraft", "item.inspect"), args("slot", slot), caller);
            if (!okOf(item)) {
                return AcceptanceOutcome.fail(id, title, "item.inspect refused slot " + slot + ": "
                        + codeOf(item) + " " + detail(item));
            }
            String itemId = String.valueOf(item.getAsJsonObject("result").get("itemId").getAsString());
            if (!itemId.equals(expected)) {
                return AcceptanceOutcome.fail(id, title, "slot " + slot + " holds " + expected
                        + " but item.inspect reported " + itemId);
            }
            return AcceptanceOutcome.pass(id, title, "slot " + slot + " reads back as " + itemId);
        });
    }

    /** The body-side reads answer for a body the module owns, and they agree with the spawn. */
    private static AcceptanceCase theBodyReadsAnswerForAnOwnedBody() {
        final String id = "ACC-ENT-4";
        final String title = "status, inventory and scan answer for a body the module owns";
        return AcceptanceCase.of(id, title, () -> {
            GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (pose == null || pose.dimensionId().isBlank()) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is nowhere to put a body");
            }
            ToolCaller owner = ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.CONSERVATIVE);
            if (TianshuRuntimePorts.find(EntitySpawnPort.class).isEmpty()) {
                return AcceptanceOutcome.skip(id, title, "requires a local server with a body registry");
            }
            try (var fixtures = new ToolExercises.Fixtures()) {
                String bodyId = fixtures.spawnViaTool(owner, ToolSide.SERVER,
                        bodyAt(DECLARED_BODY_TYPE, pose.dimensionId(), pose.x(), pose.y() + 1.0D, pose.z()),
                        pose.dimensionId());
                JsonObject status = callOnServer(ToolId.of("minecraft", "entity.status"), args("body", bodyId), owner);
                if (!okOf(status)) {
                    return AcceptanceOutcome.fail(id, title, "entity.status was refused: " + codeOf(status)
                            + " " + detail(status));
                }
                JsonObject row = status.getAsJsonObject("result");
                if (!bodyId.equals(String.valueOf(row.get("id").getAsString()))) {
                    return AcceptanceOutcome.fail(id, title, "entity.status answered for a different body: "
                            + shortEnvelope(status));
                }
                if (!pose.dimensionId().equals(String.valueOf(row.get("dimension").getAsString()))) {
                    return AcceptanceOutcome.fail(id, title, "the body reports dimension "
                            + row.get("dimension").getAsString() + ", not " + pose.dimensionId());
                }
                JsonObject inventory = callOnServer(ToolId.of("minecraft", "entity.inventory"),
                        args("body", bodyId), owner);
                if (!okOf(inventory)) {
                    return AcceptanceOutcome.fail(id, title, "entity.inventory was refused: " + codeOf(inventory)
                            + " " + detail(inventory));
                }
                JsonObject scanArgs = args("body", bodyId);
                scanArgs.addProperty("radius", 8);
                scanArgs.addProperty("blocks", "minecraft:stone");
                scanArgs.addProperty("entities", "minecraft:player");
                JsonObject scan = callOnServer(ToolId.of("minecraft", "entity.scan"), scanArgs, owner);
                if (!okOf(scan)) {
                    return AcceptanceOutcome.fail(id, title, "entity.scan was refused: " + codeOf(scan)
                            + " " + detail(scan));
                }
                return AcceptanceOutcome.pass(id, title, "status names " + bodyId + " in " + pose.dimensionId()
                        + ", inventory and scan both answered");
            }
        });
    }

    /**
     * A module's own carrier answers both halves of an inventory read.
     *
     * <p>The listing and the detail come from the same provider because nothing else can see inside this body: no vanilla
     * container stands behind it. A carrier that could be listed but not read left the model holding "an iron pickaxe in
     * slot 0" and unable to say how much life was left in it.</p>
     */
    private static AcceptanceCase aCarrierOwnBagAnswersBothHalves() {
        final String id = "ACC-ENT-6";
        final String title = "a module's own carrier lists its slots and reads one item's detail";
        return AcceptanceCase.of(id, title, () -> {
            if (!TianshuTools.serverAvailable()) {
                return AcceptanceOutcome.skip(id, title, "body tools require a Ferry server");
            }
            AcceptanceBodies bodies = new AcceptanceBodies(localPlayerId());
            Runnable unregister = EntityActors.register(bodies);
            try {
                ToolCaller owner = ToolCaller.player(
                        localPlayerId() == null ? AcceptanceBodies.OWNER : localPlayerId(), true);
                JsonObject inventory = callOnServer(ToolId.of("minecraft", "entity.inventory"),
                        args("body", AcceptanceBodies.BAG_BODY_ID), owner);
                if (!okOf(inventory)) {
                    return AcceptanceOutcome.fail(id, title, "entity.inventory was refused: " + codeOf(inventory)
                            + " " + detail(inventory));
                }
                JsonObject view = inventory.getAsJsonObject("result");
                if (!view.has("hotbar") || view.getAsJsonArray("hotbar").isEmpty()) {
                    return AcceptanceOutcome.fail(id, title, "the carrier's own slot was not reported: "
                            + shortEnvelope(inventory));
                }
                JsonObject item = callOnServer(ToolId.of("minecraft", "entity.item.inspect"),
                        args("body", AcceptanceBodies.BAG_BODY_ID, "slot", 0), owner);
                if (!okOf(item)) {
                    return AcceptanceOutcome.fail(id, title, "the carrier could list its slot but not read it: "
                            + codeOf(item) + " " + detail(item));
                }
                JsonObject read = item.getAsJsonObject("result");
                int remaining = read.get("remainingDurability").getAsInt();
                if (remaining != AcceptanceBodies.BAG_REMAINING_USES) {
                    return AcceptanceOutcome.fail(id, title,
                            "the item read came from somewhere else: remaining " + remaining);
                }
                return AcceptanceOutcome.pass(id, title, "the carrier listed slot 0 and read "
                        + read.get("itemId").getAsString() + " with " + remaining + " uses left");
            } finally {
                unregister.run();
            }
        });
    }

    /** The client's own lists answer with what this installation has. */
    private static AcceptanceCase theClientListsItsPacksAndSounds() {
        final String id = "ACC-LOC-1";
        final String title = "the client lists the packs and sounds it loaded";
        return AcceptanceCase.of(id, title, () -> {
            ToolCaller caller = ToolCaller.player(localPlayerId() == null ? "lab" : localPlayerId(), true);
            JsonObject packs = call(ToolId.of("minecraft", "client.pack.list"), new JsonObject(), caller);
            if (!okOf(packs)) {
                return AcceptanceOutcome.fail(id, title, "client.pack.list was refused: " + codeOf(packs)
                        + " " + detail(packs));
            }
            var packList = packs.getAsJsonArray("result");
            if (packList == null || packList.isEmpty()) {
                return AcceptanceOutcome.fail(id, title, "the client reported no resource packs at all: "
                        + shortEnvelope(packs));
            }
            JsonObject audio = call(ToolId.of("minecraft", "client.audio.list"), new JsonObject(), caller);
            if (!okOf(audio)) {
                return AcceptanceOutcome.fail(id, title, "client.audio.list was refused: " + codeOf(audio)
                        + " " + detail(audio));
            }
            return AcceptanceOutcome.pass(id, title, packList.size() + " packs listed, audio list answered");
        });
    }

    /**
     * Several bodies at once: every one is reachable by id and every one can be released.
     *
     * <p>An AI-driven world does not hold hundreds of NPCs, so the size checked here is the size that will really be
     * used. What it rules out is the cheap mistake: an id that only works for the first body, or a release that leaves
     * the others behind.</p>
     */
    private static AcceptanceCase severalBodiesAtOnceAreAllReachable() {
        final String id = "ACC-XEN-4";
        final String title = "several bodies at once are all reachable and all released";
        final int count = 8;
        return AcceptanceCase.of(id, title, () -> {
            GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (pose == null || pose.dimensionId().isBlank()) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is nowhere to put a body");
            }
            ToolCaller owner = ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.CONSERVATIVE);
            if (TianshuRuntimePorts.find(EntitySpawnPort.class).isEmpty()) {
                return AcceptanceOutcome.skip(id, title, "requires a local server with a body registry");
            }
            Set<String> ids = new TreeSet<>();
            try (var fixtures = new ToolExercises.Fixtures()) {
                for (int i = 0; i < count; i++) {
                    String bodyId = fixtures.spawnViaTool(owner, ToolSide.SERVER,
                            bodyAt(DECLARED_BODY_TYPE, pose.dimensionId(), pose.x() + i, pose.y() + 1.0D, pose.z()),
                            pose.dimensionId());
                    if (!ids.add(bodyId)) {
                        return AcceptanceOutcome.fail(id, title, "entity.spawn reused body id " + bodyId);
                    }
                }
                Set<String> listed = listedBodyIds(callOnServer(tool("entity.list"), new JsonObject(), owner));
                if (!listed.containsAll(ids)) {
                    return AcceptanceOutcome.fail(id, title, "expected " + ids + " in entity.list, got " + listed);
                }
            }
            Set<String> after = listedBodyIds(callOnServer(tool("entity.list"), new JsonObject(), owner));
            for (String bodyId : ids) {
                if (after.contains(bodyId)) {
                    return AcceptanceOutcome.fail(id, title, "body " + bodyId + " is still listed after release");
                }
            }
            return AcceptanceOutcome.pass(id, title, count + " bodies created, all listed, all released");
        });
    }

    /**
     * The three id-driven query tools answer a real id with a real answer.
     *
     * <p>They are the cheap half of "knowing what exists": a recipe, a loot table and a tag are all looked up by id and
     * answered from the game's own data. A tool that silently returns an empty payload is indistinguishable from a
     * missing tool, so each answer has to carry more than its envelope.</p>
     */
    private static AcceptanceCase theQueryToolsAnswerARealId() {
        final String id = "ACC-QRY-1";
        final String title = "recipe, loot and tag lookups answer a real id";
        return AcceptanceCase.of(id, title, () -> {
            ToolCaller caller = ToolCaller.player(localPlayerId() == null ? "lab" : localPlayerId(), true);
            JsonObject recipeArgs = new JsonObject();
            recipeArgs.addProperty("outputItemId", "minecraft:stick");
            JsonObject lootArgs = new JsonObject();
            lootArgs.addProperty("blockId", "minecraft:stone");
            JsonObject tagArgs = new JsonObject();
            tagArgs.addProperty("tagId", "minecraft:logs");
            Map<ToolId, JsonObject> checks = new LinkedHashMap<>();
            checks.put(ToolId.of("minecraft", "recipe.query"), recipeArgs);
            checks.put(ToolId.of("minecraft", "loot.query"), lootArgs);
            checks.put(ToolId.of("minecraft", "tag.query"), tagArgs);
            for (Map.Entry<ToolId, JsonObject> check : checks.entrySet()) {
                JsonObject envelope = call(check.getKey(), check.getValue(), caller);
                String code = codeOf(envelope);
                if (!okOf(envelope)) {
                    if ("DISABLED".equals(code)) {
                        return AcceptanceOutcome.skip(id, title, check.getKey() + " is switched off in this instance");
                    }
                    return AcceptanceOutcome.fail(id, title, check.getKey() + " refused a real id: " + code
                            + " " + detail(envelope));
                }
                if (payloadSize(envelope) < 16) {
                    return AcceptanceOutcome.fail(id, title, check.getKey()
                            + " answered an empty payload for a real id: " + shortEnvelope(envelope));
                }
            }
            return AcceptanceOutcome.pass(id, title, "recipe, loot and tag each resolved a real id");
        });
    }

    /**
     * The player and a body read the same block identically.
     *
     * <p>The split pair (player side and body side) shares one world operation, so the only way this can go wrong is a
     * wiring mistake on the way in. Both readings name the same block, which is a much stronger statement than "two
     * envelopes came back".</p>
     */
    private static AcceptanceCase aPlayerAndABodyReadTheSameBlock() {
        final String id = "ACC-INS-1";
        final String title = "the player and a body read the same block identically";
        return AcceptanceCase.of(id, title, () -> {
            GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (pose == null || pose.dimensionId().isBlank()) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is no block under the player");
            }
            int x = (int) Math.floor(pose.x());
            int z = (int) Math.floor(pose.z());
            ToolCaller caller = ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.CONSERVATIVE);
            int[] solid = ToolExercises.solidNear(caller, x, (int) Math.floor(pose.y()), z);
            if (solid == null) {
                // The block under the player is not always there: a body that dug here earlier left a hole, and a
                // case that assumes a floor measures the last run instead of this one.
                return AcceptanceOutcome.skip(id, title, "no solid block is within reach of the player to read");
            }
            x = solid[0];
            int y = solid[1];
            z = solid[2];
            JsonObject args = new JsonObject();
            args.addProperty("x", x);
            args.addProperty("y", y);
            args.addProperty("z", z);
            JsonObject playerReading = call(ToolId.of("minecraft", "block.inspect"), args, caller);
            if (!okOf(playerReading)) {
                return AcceptanceOutcome.fail(id, title, "block.inspect refused the position: "
                        + codeOf(playerReading) + " " + detail(playerReading));
            }
            String playerBlock = blockIdOf(playerReading);
            if (playerBlock.isBlank()) {
                return AcceptanceOutcome.fail(id, title, "block.inspect answered without a block id: "
                        + shortEnvelope(playerReading));
            }
            if (TianshuRuntimePorts.find(EntitySpawnPort.class).isEmpty()) {
                return AcceptanceOutcome.skip(id, title, "requires a local server with a body registry");
            }
            try (var fixtures = new ToolExercises.Fixtures()) {
                String bodyId = fixtures.spawnViaTool(caller, ToolSide.SERVER,
                        bodyAt(DECLARED_BODY_TYPE, pose.dimensionId(), x + 0.5D, y + 1.0D, z + 0.5D),
                        pose.dimensionId());
                JsonObject bodyArgs = new JsonObject();
                bodyArgs.addProperty("body", bodyId);
                bodyArgs.addProperty("x", x);
                bodyArgs.addProperty("y", y);
                bodyArgs.addProperty("z", z);
                JsonObject bodyReading = callOnServer(ToolId.of("minecraft", "entity.block.inspect"), bodyArgs, caller);
                if (!okOf(bodyReading)) {
                    return AcceptanceOutcome.fail(id, title, "entity.block.inspect was refused for the body it owns: "
                            + codeOf(bodyReading) + " " + detail(bodyReading));
                }
                String bodyBlock = blockIdOf(bodyReading);
                if (!playerBlock.equals(bodyBlock)) {
                    return AcceptanceOutcome.fail(id, title, "the two sides disagree about the same block: player "
                            + playerBlock + ", body " + bodyBlock);
                }
                return AcceptanceOutcome.pass(id, title, "both sides read " + playerBlock + " at " + x + "," + y + "," + z);
            }
        });
    }

    /** The block id inside a reading, or an empty string when the answer has none. */
    private static String blockIdOf(JsonObject envelope) {
        try {
            return String.valueOf(envelope.getAsJsonObject("result").get("blockId").getAsString()).trim();
        } catch (RuntimeException malformed) {
            return "";
        }
    }

    /** How many characters of payload came back; zero when there is no result at all. */
    private static int payloadSize(JsonObject envelope) {
        if (envelope == null || !envelope.has("result") || envelope.get("result").isJsonNull()) {
            return 0;
        }
        return envelope.get("result").toString().trim().length();
    }

    /** The server resolves the player's position when the agent sends only the body kind. */
    private static AcceptanceCase aBodyCreatedOnTheServerIsVisibleToTheClient() {
        final String id = "ACC-XEN-1";
        final String title = "a body the server creates is visible to the client through the tool channel";
        return AcceptanceCase.of(id, title, () -> {
            GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (pose == null || pose.dimensionId().isBlank()) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is nowhere to put a body");
            }
            ToolCaller caller = ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.CONSERVATIVE);
            if (!TianshuTools.serverAvailable() && !LabModule.requiresServerCatalogue()) {
                return AcceptanceOutcome.skip(id, title, "requires a Ferry server");
            }
            String bodyId;
            try (var fixtures = new ToolExercises.Fixtures()) {
                bodyId = fixtures.spawnViaTool(caller, ToolSide.CLIENT, args("kind", DECLARED_BODY_TYPE),
                        pose.dimensionId());
                Set<String> listed = listedBodyIds(call(tool("entity.list"), new JsonObject(), caller));
                if (!listed.contains(bodyId)) {
                    return AcceptanceOutcome.fail(id, title, "the server created " + bodyId
                            + " but the client's entity.list does not show it");
                }
            }
            Set<String> after = listedBodyIds(call(tool("entity.list"), new JsonObject(), caller));
            if (after.contains(bodyId)) {
                return AcceptanceOutcome.fail(id, title, "entity.release confirmed removal but " + bodyId
                        + " is still listed");
            }
            return AcceptanceOutcome.pass(id, title, "created " + bodyId + " beside the player, saw it"
                    + " through entity.list, and it was gone again after the release");
        });
    }

    private static JsonObject bodyAt(String kind, String dimension, double x, double y, double z) {
        return args("kind", kind, "dimension", dimension, "x", x, "y", y, "z", z);
    }

    /** A failed or malformed list must never count as evidence that a body disappeared. */
    private static Set<String> listedBodyIds(JsonObject envelope) {
        if (!okOf(envelope)) {
            throw new IllegalStateException("entity.list failed: " + shortEnvelope(envelope));
        }
        JsonElement rows = resultOf(envelope).get("bodies");
        if (rows == null || !rows.isJsonArray()) {
            throw new IllegalStateException("entity.list returned no bodies array: " + shortEnvelope(envelope));
        }
        Set<String> ids = new TreeSet<>();
        for (JsonElement row : rows.getAsJsonArray()) {
            String id = stringOf(row.getAsJsonObject(), "id");
            if (id.isBlank()) {
                throw new IllegalStateException("entity.list returned a body without an id: " + row);
            }
            ids.add(id);
        }
        return ids;
    }

    /** Whether this side was offered the tool at all. */
    private static boolean offered(ToolId tool) {
        return TianshuTools.find(tool) != null;
    }

    /** The skip a case returns when the server never named its tool. */
    private static AcceptanceOutcome notOfferedHere(String id, String title, ToolId tool) {
        return AcceptanceOutcome.skip(id, title, tool + " was not offered on this side: a server below the FULL tier"
                + " does not name cheat-grade actions, so there is no switch to observe");
    }

    private static String detail(JsonObject envelope) {
        var element = envelope.get("message");
        if (element == null || !element.isJsonPrimitive()) {
            element = envelope.get("detail");
        }
        return element == null || !element.isJsonPrimitive() ? "" : element.getAsString();
    }

    /** The id the platform resolves a client-side call to, or {@code null} before a world is loaded. */
    private static String localPlayerId() {
        ClientGameContextPort context = AcceptanceEnvironment.gameContext();
        if (context == null) {
            return null;
        }
        try {
            String player = AcceptanceEnvironment.readGame(ClientGameContextPort::playerId);
            return player == null || player.isBlank() ? null : player;
        } catch (RuntimeException notReady) {
            return null;
        }
    }

    /**
     * Calls a tool that ships switched off, turning it on for this one call and restoring it afterwards.
     */
    private static JsonObject callEnabled(ToolId tool, JsonObject args, ToolCaller caller) throws Exception {
        if (!offered(tool)) {
            throw new IllegalStateException(tool + " is not offered on this side");
        }
        boolean wasEnabled = TianshuTools.isEnabled(tool);
        try {
            if (!wasEnabled) {
                TianshuTools.setEnabled(tool, true);
            }
            return call(tool, args, caller);
        } finally {
            if (!wasEnabled) {
                TianshuTools.clearEnabledOverride(tool);
            }
        }
    }

    private static String shortEnvelope(JsonObject envelope) {
        String text = String.valueOf(envelope);
        return text.length() <= 160 ? text : text.substring(0, 160) + "…";
    }

    private static void captureThrowing(String name, Runnable capture, List<String> threw) {
        try {
            capture.run();
        } catch (RuntimeException failure) {
            threw.add(name + " (" + failure.getClass().getSimpleName() + ")");
        }
    }

    private static Path downloadTarget() {
        return Path.of("tianshu-lab", "acceptance-download", "model.onnx");
    }

    private static Path temporaryOf(Path target) {
        return target.resolveSibling(target.getFileName() + ".downloading");
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
            Files.deleteIfExists(temporaryOf(file));
            Files.deleteIfExists(file.resolveSibling(file.getFileName() + ".downloading.meta"));
        } catch (IOException ignored) {
            // Best effort: a leftover fixture file must not fail the case that created it.
        }
    }

    private static ModelDownloadHttpClient.RetryPolicy retryPolicy(int attempts) {
        return new ModelDownloadHttpClient.RetryPolicy(attempts, 2_000, 2_000, 0L);
    }

    private static JsonObject readCapability(String capabilityId, JsonObject arguments) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("id", capabilityId);
        if (arguments != null) {
            args.add("arguments", arguments.deepCopy());
        }
        return call(READ_TOOL, args, ToolCaller.player("lab", true));
    }

    private static Set<String> listedIds(ToolCaller caller) {
        Set<String> ids = new TreeSet<>();
        for (ToolSpec spec : TianshuTools.catalog(caller, ToolSide.CLIENT)) {
            ids.add(spec.id().toString());
        }
        return ids;
    }

    private static boolean lists(ToolCaller caller, ToolId id) {
        for (ToolSpec spec : TianshuTools.catalog(caller, ToolSide.CLIENT)) {
            if (spec.id().equals(id)) {
                return true;
            }
        }
        return false;
    }

    /** A local server call exercises module ownership independently of the player's connection. */
    private static JsonObject callOnServer(ToolId tool, JsonObject args, ToolCaller caller) throws Exception {
        return TianshuTools.callJson(tool, args, caller, ToolSide.SERVER)
                .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private static JsonObject call(ToolId tool, JsonObject args, ToolCaller caller) throws Exception {
        return TianshuTools.callJson(tool, args, caller, ToolSide.CLIENT)
                .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Reading the open container is a local read: it must answer with a value whether or not a container is open.
     *
     * <p>Without this the model has no way to learn the slot indexes {@code container.transfer} takes, which is the
     * whole reason the tool exists.</p>
     */
    private static AcceptanceCase theOpenContainerComesBackAsAValue() {
        final String id = "ACC-CNR-1";
        final String title = "the open container comes back as a value, container or not";
        return AcceptanceCase.of(id, title, () -> {
            JsonObject envelope = call(ToolId.of("minecraft", "container.inspect"), new JsonObject(),
                    ToolCaller.player(localPlayerId() == null ? "lab" : localPlayerId(), true));
            String code = codeOf(envelope);
            JsonElement result = envelope.get("result");
            if (result == null || !result.isJsonObject()) {
                return AcceptanceOutcome.fail(id, title, "no result object: " + code + " " + shortEnvelope(envelope));
            }
            JsonObject view = result.getAsJsonObject();
            if (!view.has("open") || !view.get("open").isJsonPrimitive()) {
                return AcceptanceOutcome.fail(id, title, "open is not a value: " + shortEnvelope(envelope));
            }
            if (!view.has("entries") || !view.get("entries").isJsonArray()) {
                return AcceptanceOutcome.fail(id, title, "entries is not a list: " + shortEnvelope(envelope));
            }
            return AcceptanceOutcome.pass(id, title,
                    "open=" + view.get("open").getAsBoolean() + " entries=" + view.getAsJsonArray("entries").size());
        });
    }

    /** Handing something over is aimed at someone; a call with no receiver is malformed before any world is touched. */
    private static AcceptanceCase handingItemsOverNeedsAReceiver() {
        final String id = "ACC-GIV-1";
        final String title = "a hand-over without a receiver is refused as INVALID_ARGS";
        return AcceptanceCase.of(id, title, () -> {
            if (!offered(ToolId.of("minecraft", "entity.give"))) {
                return notOfferedHere(id, title, ToolId.of("minecraft", "entity.give"));
            }
            AcceptanceBodies bodies = new AcceptanceBodies(localPlayerId());
            Runnable unregister = EntityActors.register(bodies);
            try {
                JsonObject args = new JsonObject();
                args.addProperty("body", AcceptanceBodies.BODY_ID);
                args.addProperty("slot", 0);
                args.addProperty("count", 1);
                JsonObject envelope = callEnabled(ToolId.of("minecraft", "entity.give"), args,
                        ToolCaller.body(AcceptanceBodies.BODY_ID, ToolCaller.mod(LabModuleRegistration.MOD_ID)));
                String code = codeOf(envelope);
                if ("INVALID_ARGS".equals(code)) {
                    return AcceptanceOutcome.pass(id, title,
                            "the missing receiver is refused before anything moves");
                }
                if ("DISABLED".equals(code)) {
                    return AcceptanceOutcome.skip(id, title, "the server has the body actions switch off");
                }
                if ("NO_PERMISSION".equals(code)) {
                    return AcceptanceOutcome.skip(id, title, "the local player is not an operator in this world");
                }
                return AcceptanceOutcome.fail(id, title, "expected INVALID_ARGS, got " + code + " "
                        + shortEnvelope(envelope));
            } finally {
                unregister.run();
            }
        });
    }

    /** A line of blocks grows in one of six directions; an unknown name is refused before any block is placed. */
    private static AcceptanceCase aPlacementLineNeedsAKnownDirection() {
        final String id = "ACC-PLC-1";
        final String title = "a placement line refuses an unknown direction as INVALID_ARGS";
        return AcceptanceCase.of(id, title, () -> {
            if (!TianshuTools.serverAvailable()) {
                return AcceptanceOutcome.skip(id, title, "entity tools require a Ferry server");
            }
            AcceptanceBodies bodies = new AcceptanceBodies(localPlayerId());
            Runnable unregister = EntityActors.register(bodies);
            try {
                JsonObject args = new JsonObject();
                args.addProperty("body", AcceptanceBodies.BODY_ID);
                args.addProperty("item", "minecraft:stone");
                args.addProperty("x", 0);
                args.addProperty("y", 64);
                args.addProperty("z", 0);
                args.addProperty("direction", "sideways");
                args.addProperty("count", 3);
                JsonObject envelope = call(ToolId.of("minecraft", "entity.place.line"), args,
                        ToolCaller.body(AcceptanceBodies.BODY_ID, ToolCaller.mod(LabModuleRegistration.MOD_ID)));
                String code = codeOf(envelope);
                if ("INVALID_ARGS".equals(code)) {
                    return AcceptanceOutcome.pass(id, title,
                            "the unknown direction is refused before any block is placed");
                }
                return AcceptanceOutcome.fail(id, title, "expected INVALID_ARGS, got " + code + " "
                        + shortEnvelope(envelope));
            } finally {
                unregister.run();
            }
        });
    }

    // ---------------------------------------------------------------- ACC-FLOW-1..3: control and disturbances

    /**
     * A long walk is stopped by the consumer and the original call still reports what happened.
     *
     * <p>The point of the handle is that stopping is not a second call with its own answer: the caller keeps waiting
     * on the first one. This case checks that the receipt says stopped, the body is nowhere near the destination, and
     * the body can still be asked what it is doing.</p>
     */
    private static AcceptanceCase aLongWalkCanBeStopped() {
        return receiptCase("ACC-FLOW-1", "a long walk is stopped and the original call reports the stop",
                (fixtures, caller, body, at) -> {
                    double farX = Math.floor(at.x()) + 60.5D;
                    JsonObject args = args("body", body, "x", farX, "y", at.y(), "z", at.z(),
                            "dimension", at.dimension());
                    ToolCallHandle handle = TianshuTools.callHandled(tool("entity.move"), args, caller, ToolSide.CLIENT);
                    String seen = "";
                    for (int attempt = 0; attempt < 40; attempt++) {
                        Thread.sleep(150L);
                        JsonObject status = resultOf(callPaced(tool("entity.action"), args("body", body),
                                caller, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS));
                        JsonObject operation = status.has("operation") && status.get("operation").isJsonObject()
                                ? status.getAsJsonObject("operation") : null;
                        if (operation != null) {
                            seen = stringOf(operation, "tool") + "/" + operation.get("progress");
                            if (operation.get("cancelable").getAsBoolean()) {
                                break;
                            }
                        }
                        if (handle.result().isDone()) {
                            throw new AssertionError("the walk finished before it could be stopped");
                        }
                    }
                    StopRequestStatus status = handle.requestStopStatus();
                    if (status != StopRequestStatus.ACCEPTED && status != StopRequestStatus.ALREADY_REQUESTED) {
                        throw new AssertionError("the walk did not accept a stop request: " + status + " (" + seen + ")");
                    }
                    JsonObject receipt = handle.result().get(MINE_BREAK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    // A stopped call answers as a cancelled envelope whose report still carries the action outcome.
                    JsonObject report = receipt.has("report") && receipt.get("report").isJsonObject()
                            ? receipt.getAsJsonObject("report") : new JsonObject();
                    String outcome = report.has("outcome") ? stringOf(report, "outcome") : stringOf(receipt, "outcome");
                    String code = stringOf(receipt, "code");
                    if (!"STOPPED".equals(outcome) && !"CANCELLED".equals(outcome) && !"CANCELLED".equals(code)) {
                        throw new AssertionError("the stopped walk reported " + outcome + "/" + code + ": " + receipt);
                    }
                    outcome = "CANCELLED".equals(code) ? "CANCELLED" : outcome;
                    ActorPosition landed = AcceptanceEnvironment.awaitLanding(body);
                    if (landed.x() > Math.floor(at.x()) + 20.0D) {
                        throw new AssertionError("the body kept walking to " + landed.x() + " after the stop");
                    }
                    JsonObject idle = resultOf(callPaced(tool("entity.action"), args("body", body),
                            caller, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS));
                    if (idle.has("operation") && !idle.get("operation").isJsonNull()) {
                        throw new AssertionError("the body still reports an action after the stop: " + idle);
                    }
                    return "stopped a walk at x=" + String.format(java.util.Locale.ROOT, "%.1f", landed.x())
                            + " with " + outcome + " after the start reported " + seen;
                });
    }

    /** A detached call is reachable by task id, and its result arrives without anyone waiting on the first call. */
    private static AcceptanceCase aTaskCanBeStartedAndCollected() {
        return receiptCase("ACC-FLOW-2", "a detached tool call is listed, stopped and collected by task id",
                (fixtures, caller, body, at) -> {
                    JsonObject moveArgs = args("body", body, "x", Math.floor(at.x()) + 60.5D, "y", at.y(),
                            "z", at.z(), "dimension", at.dimension());
                    JsonObject startArgs = new JsonObject();
                    startArgs.addProperty("tool", "minecraft:entity.move");
                    startArgs.add("args", moveArgs);
                    JsonObject start = resultOf(callPaced(tool("task.start"), startArgs,
                            caller, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS));
                    String taskId = stringOf(start, "taskId");
                    if (taskId.isBlank()) {
                        throw new AssertionError("task.start did not return a task id: " + start);
                    }
                    if (!"caller_query".equals(stringOf(start, "completionDelivery"))) {
                        throw new AssertionError("task.start must say who collects the result: " + start);
                    }
                    Thread.sleep(300L);
                    JsonObject listed = resultOf(callPaced(tool("task.list"), args(),
                            caller, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS));
                    if (!listed.toString().contains(taskId)) {
                        throw new AssertionError("the started task is not listed: " + listed);
                    }
                    JsonObject stopped = resultOf(callPaced(tool("task.stop"), args("taskId", taskId),
                            caller, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS));
                    String stopRequest = stringOf(stopped, "stopRequest");
                    if (!"ACCEPTED".equals(stopRequest) && !"ALREADY_REQUESTED".equals(stopRequest)
                            && !"ALREADY_FINISHED".equals(stopRequest)) {
                        throw new AssertionError("task.stop did not accept the request: " + stopped);
                    }
                    // task.result answers with the task until the call finishes, then carries the original envelope.
                    JsonObject collected = new JsonObject();
                    for (int attempt = 0; attempt < 60; attempt++) {
                        collected = resultOf(callPaced(tool("task.result"), args("taskId", taskId),
                                caller, ToolSide.CLIENT, MINE_BREAK_TIMEOUT_SECONDS));
                        if (collected.has("result") && collected.get("result").isJsonObject()
                                && collected.getAsJsonObject("result").has("ok")) {
                            collected = collected.getAsJsonObject("result");
                            break;
                        }
                        Thread.sleep(200L);
                    }
                    JsonObject collectedReport = collected.has("report") && collected.get("report").isJsonObject()
                            ? collected.getAsJsonObject("report") : new JsonObject();
                    String outcome = collectedReport.has("outcome")
                            ? stringOf(collectedReport, "outcome") : stringOf(collected, "outcome");
                    if (!"STOPPED".equals(outcome) && !"CANCELLED".equals(outcome)
                            && !"CANCELLED".equals(stringOf(collected, "code"))) {
                        throw new AssertionError("the detached call was not stopped by its task id: " + collected);
                    }
                    outcome = "STOPPED".equals(outcome) || "CANCELLED".equals(outcome) ? outcome : "CANCELLED";
                    return "started " + taskId + ", listed it, stopped it and collected a " + outcome + " receipt";
                });
    }

    /** A target that disappears before the action is attempted must fail clearly instead of reporting a change. */
    private static AcceptanceCase aStolenTargetFailsClearly() {
        return receiptCase("ACC-FLOW-3", "a target that vanished before the action reports no change",
                (fixtures, caller, body, at) -> {
                    String playerId = localPlayerId();
                    if (playerId == null) {
                        throw new ToolExercises.NotApplicable("the bench cannot name the local player");
                    }
                    ToolCaller operator = ToolCaller.player(playerId, true);
                    boolean wasEnabled = TianshuTools.isEnabled(tool("server.setblock"));
                    TianshuTools.setEnabled(tool("server.setblock"), true);
                    fixtures.own(() -> {
                        if (!wasEnabled) {
                            TianshuTools.clearEnabledOverride(tool("server.setblock"));
                        }
                    });
                    int[] spot = logColumn(operator, body, caller, at);
                    fixtures.own(() -> clearColumn(operator, spot));
                    placeBlock(operator, spot, "minecraft:air");
                    placeBlock(operator, new int[]{spot[0], spot[1] + 1, spot[2]}, "minecraft:air");
                    JsonObject mined = callPaced(tool("entity.mine"),
                            args("body", body, "x", spot[0], "y", spot[1], "z", spot[2]),
                            caller, ToolSide.CLIENT, MINE_BREAK_TIMEOUT_SECONDS);
                    JsonObject result = resultOf(mined);
                    String outcome = stringOf(result, "outcome");
                    if ("DONE".equals(outcome)) {
                        throw new AssertionError("mining an empty spot reported DONE: " + mined);
                    }
                    JsonObject report = result.has("report") && result.get("report").isJsonObject()
                            ? result.getAsJsonObject("report") : new JsonObject();
                    if (report.has("changed") && report.get("changed").getAsBoolean()) {
                        throw new AssertionError("a failed mine claimed a block change: " + mined);
                    }
                    if (!"minecraft:air".equals(bodyBlockAt(body, caller, spot))) {
                        throw new AssertionError("something appeared where the target had been: "
                                + bodyBlockAt(body, caller, spot));
                    }
                    return "mining the taken target reported " + outcome + " with no block change";
                });
    }

    // ---------------------------------------------------------------- ACC-TREE-1: the whole chain
    // ---------------------------------------------------------------- ACC-TREE-1: the whole chain

    private static final String OAK_LOG = "minecraft:oak_log";

    /**
     * The §11 walk-through, one platform step at a time: find the target, walk to it, mine it, collect it, craft.
     *
     * <p>The trees are two placed logs beside the body rather than a grown tree, because the bench must be able to
     * put the world back exactly. Nothing here asks the model anything: this proves the calls a model would make can
     * be made in order and that each answer is consistent with the world and the pack.</p>
     *
     * <p>The bench instance needs {@code autonomy.ceiling=full} in {@code config/Tianshu/server.properties}: placing
     * the fixtures is a server action, and the server decides that on its own ceiling rather than on the caller's
     * claim. The case turns the action switch on for its own duration and restores it.</p>
     */
    private static AcceptanceCase aTreeBecomesPlanks() {
        return receiptCase("ACC-TREE-1", "one named tree is found, walked to, mined, collected and crafted into planks",
                (fixtures, caller, body, at) -> {
                    String playerId = localPlayerId();
                    if (playerId == null) {
                        throw new ToolExercises.NotApplicable("the bench cannot name the local player");
                    }
                    ToolCaller operator = ToolCaller.player(playerId, true);
                    boolean wasEnabled = TianshuTools.isEnabled(tool("server.setblock"));
                    TianshuTools.setEnabled(tool("server.setblock"), true);
                    fixtures.own(() -> {
                        if (!wasEnabled) {
                            TianshuTools.clearEnabledOverride(tool("server.setblock"));
                        }
                    });
                    int[] base = logColumn(operator, body, caller, at);
                    int[] top = {base[0], base[1] + 1, base[2]};
                    fixtures.own(() -> clearColumn(operator, base));

                    JsonObject scan = scanOf(caller, body, OAK_LOG, 16);
                    JsonArray hits = scan.getAsJsonArray("blocks");
                    if (hits.isEmpty() || !sameSpot(hits.get(0).getAsJsonObject(), base)) {
                        throw new AssertionError("the nearest log should be the one beside the body: " + scan);
                    }
                    JsonObject moved = resultOf(callPaced(tool("entity.move"),
                            args("body", body, "x", base[0] - 1.5D, "y", base[1], "z", base[2] + 0.5D,
                                    "dimension", at.dimension()),
                            caller, ToolSide.CLIENT, MINE_BREAK_TIMEOUT_SECONDS));
                    if (!"DONE".equals(stringOf(moved, "outcome")) && !"NO_EFFECT".equals(stringOf(moved, "outcome"))) {
                        throw new AssertionError("the body could not walk to the tree: " + moved);
                    }
                    for (int[] spot : List.of(base, top)) {
                        JsonObject mined = resultOf(callPaced(tool("entity.mine"),
                                args("body", body, "x", spot[0], "y", spot[1], "z", spot[2]),
                                caller, ToolSide.CLIENT, MINE_BREAK_TIMEOUT_SECONDS));
                        if (!"DONE".equals(stringOf(mined, "outcome"))
                                || !"minecraft:air".equals(bodyBlockAt(body, caller, spot))) {
                            throw new AssertionError("mining " + describe(spot) + " reported " + mined
                                    + " and left " + bodyBlockAt(body, caller, spot));
                        }
                    }
                    JsonObject pickup = resultOf(callPaced(tool("entity.pickup"),
                            args("body", body, "radius", 6), caller, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS));
                    if (!"NONE".equals(stringOf(pickup, "reason"))
                            || countOf(bodyInventoryView(body, caller), OAK_LOG) < 2) {
                        throw new AssertionError("the two logs did not reach the pack: " + pickup);
                    }
                    // A crafting table has to be within reach of the body: the bench puts one down beside it.
                    int[] table = placeTable(operator, body, caller, at, base);
                    fixtures.own(() -> clearColumn(operator, table));
                    JsonObject recipes = resultOf(callPaced(tool("entity.craft.available"),
                            args("body", body, "limit", 64), caller, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS));
                    String planks = planksRecipe(recipes);
                    JsonObject crafted = resultOf(callPaced(tool("entity.craft"),
                            args("body", body, "recipeId", planks), caller, ToolSide.CLIENT, CRAFT_TIMEOUT_SECONDS));
                    int made = countOf(bodyInventoryView(body, caller), "minecraft:oak_planks");
                    boolean craftSucceeded = crafted.has("crafted")
                            ? crafted.get("crafted").getAsBoolean()
                            : "DONE".equals(stringOf(crafted, "outcome"));
                    if (!craftSucceeded || made < 4) {
                        throw new AssertionError("crafting " + planks + " produced " + made + " planks: " + crafted);
                    }
                    return "found " + describe(base) + ", walked there, mined two logs, collected them and crafted "
                            + made + " planks with " + planks;
                });
    }

    private static final long CRAFT_TIMEOUT_SECONDS = 30L;

    /** Places two logs in an empty column beside the body and returns the lower one. */
    private static int[] logColumn(ToolCaller operator, String body, ToolCaller reader, ActorPosition at) throws Exception {
        for (int[] offset : PERCEPTION_SPOTS) {
            int[] base = {(int) Math.floor(at.x()) + offset[0], (int) Math.floor(at.y()), (int) Math.floor(at.z()) + offset[2]};
            String lower = bodyBlockAt(body, reader, base);
            String upper = bodyBlockAt(body, reader, new int[]{base[0], base[1] + 1, base[2]});
            String ground = bodyBlockAt(body, reader, new int[]{base[0], base[1] - 1, base[2]});
            if (!"minecraft:air".equals(lower) || !"minecraft:air".equals(upper)
                    || "minecraft:air".equals(ground)) {
                continue;
            }
            placeBlock(operator, base, OAK_LOG);
            placeBlock(operator, new int[]{base[0], base[1] + 1, base[2]}, OAK_LOG);
            if (OAK_LOG.equals(bodyBlockAt(body, reader, base))) {
                return base;
            }
        }
        throw new ToolExercises.NotApplicable("no empty ground beside the body to stand a log on");
    }

    /** Places a crafting table on empty ground beside the body, skipping the column the logs stand in. */
    private static int[] placeTable(ToolCaller operator, String body, ToolCaller reader, ActorPosition at,
                                    int[] used) throws Exception {
        List<int[]> spots = new ArrayList<>();
        int[][] extra = {{1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {1, 0, 1}, {-1, 0, -1}};
        for (int[] offset : extra) {
            spots.add(new int[]{(int) Math.floor(at.x()) + offset[0], (int) Math.floor(at.y()),
                    (int) Math.floor(at.z()) + offset[2]});
        }
        for (int[] spot : spots) {
            if (spot[0] == used[0] && spot[1] == used[1] && spot[2] == used[2]) {
                continue;
            }
            if (!"minecraft:air".equals(bodyBlockAt(body, reader, spot))) {
                continue;
            }
            if ("minecraft:air".equals(bodyBlockAt(body, reader, new int[]{spot[0], spot[1] - 1, spot[2]}))) {
                continue;
            }
            placeBlock(operator, spot, "minecraft:crafting_table");
            if ("minecraft:crafting_table".equals(bodyBlockAt(body, reader, spot))) {
                return spot;
            }
        }
        throw new ToolExercises.NotApplicable("no room beside the body for a crafting table");
    }

    private static void clearColumn(ToolCaller operator, int[] base) {
        try {
            placeBlock(operator, new int[]{base[0], base[1] + 1, base[2]}, "minecraft:air");
            placeBlock(operator, base, "minecraft:air");
        } catch (Exception ignored) {
            // The body may already have mined them; a failed cleanup is not a case failure.
        }
    }

    /** The recipe id in {@code craftable} whose output is oak planks, preferring the plain 1-log recipe. */
    private static String planksRecipe(JsonObject recipes) {
        JsonArray list = recipes.has("recipes") ? recipes.getAsJsonArray("recipes")
                : recipes.has("craftable") ? recipes.getAsJsonArray("craftable") : null;
        List<String> candidates = new ArrayList<>();
        if (list != null) {
            for (var entry : list) {
                JsonObject recipe = entry.getAsJsonObject();
                String id = stringOf(recipe, "recipeId");
                String output = recipe.has("output") ? stringOf(recipe.getAsJsonObject("output"), "itemId")
                        : stringOf(recipe, "itemId");
                if ("minecraft:oak_planks".equals(output) || id.contains("oak_planks")) {
                    candidates.add(id);
                }
            }
        }
        if (candidates.isEmpty()) {
            throw new AssertionError("no planks recipe was offered: " + recipes);
        }
        candidates.sort((left, right) -> left.length() - right.length());
        return candidates.get(0);
    }

    // ---------------------------------------------------------------- ACC-PER-1/2: perception

    /** The four horizontal neighbours a placed target may take around a body, nearest side first. */
    private static final int[][] PERCEPTION_SPOTS = {{2, 0, 0}, {-2, 0, 0}, {0, 0, 2}, {0, 0, -2}};

    /**
     * Two subjects, two targets: each answers about its own, and the body walks to the one that was named.
     *
     * <p>This is the platform half of "the player points at one tree and the body is next to another". The player's
     * crosshair travels through presence and the dialogue delivery, which the intake and presence cases cover; what
     * is checked here is that a caller can tell two subjects apart — the same scan returns the ground under
     * <em>this</em> body, gaze answers what <em>this</em> body looks at, and a move goes to the named coordinates
     * rather than to whatever was nearest.</p>
     *
     * <p>No block is placed: a superflat world already has ground under every body, so the case needs no operator
     * switch and no item in anyone's hand.</p>
     */
    private static AcceptanceCase twoSubjectsPerceiveDifferentTargets() {
        return receiptCase("ACC-PER-1", "two subjects look at different blocks and the body walks to the named one",
                (fixtures, caller, first, firstAt) -> {
                    String second = fixtures.spawnViaTool(caller, ToolSide.CLIENT,
                            bodyAt(DECLARED_BODY_TYPE, firstAt.dimension(),
                                    Math.floor(firstAt.x()) + 9.5D, firstAt.y(), Math.floor(firstAt.z()) + 9.5D),
                            firstAt.dimension());
                    ActorPosition secondAt = AcceptanceEnvironment.awaitLanding(second);
                    int[] near = groundUnder(firstAt);
                    int[] own = groundUnder(secondAt);
                    String ground = bodyBlockAt(first, caller, near);
                    if ("minecraft:air".equals(ground) || !ground.equals(bodyBlockAt(second, caller, own))) {
                        throw new ToolExercises.NotApplicable("the two bodies do not stand on the same kind of ground");
                    }
                    if (near[0] == own[0] && near[1] == own[1] && near[2] == own[2]) {
                        throw new ToolExercises.NotApplicable("the two bodies stand on the same block");
                    }
                    int[] named = groundNear(second, caller, own);
                    if (named[0] == near[0] && named[1] == near[1] && named[2] == near[2]) {
                        throw new ToolExercises.NotApplicable("no other ground block beside the second body");
                    }

                    JsonObject firstScan = scanOf(caller, first, ground, 4);
                    JsonArray firstHits = firstScan.getAsJsonArray("blocks");
                    if (!anySpot(firstHits, near) || anySpot(firstHits, own) || anySpot(firstHits, named)) {
                        throw new AssertionError("the first body should only see the ground under itself, got "
                                + firstScan);
                    }
                    JsonObject secondScan = scanOf(caller, second, ground, 4);
                    if (!anySpot(secondScan.getAsJsonArray("blocks"), own)
                            || anySpot(secondScan.getAsJsonArray("blocks"), near)) {
                        throw new AssertionError("the second body should see its own ground and not the first's: "
                                + secondScan);
                    }
                    if (doubleOf(firstHits.get(0).getAsJsonObject(), "distance")
                            > doubleOf(firstHits.get(firstHits.size() - 1).getAsJsonObject(), "distance")) {
                        throw new AssertionError("scan results are not ordered by distance: " + firstScan);
                    }

                    // Gaze is checked by the adapter's ray gametest, where the world can be arranged for it; here
                    // the point is that the two subjects answer from their own positions and that the walk goes to
                    // the coordinates that were named rather than to the nearest hit.
                    JsonObject gaze = resultOf(callPaced(tool("entity.gaze"), args("body", first, "maxDistance", 16),
                            caller, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS));
                    if (gaze.get("hit").getAsBoolean() && !"BLOCK".equals(stringOf(gaze.getAsJsonObject("target"), "kind"))
                            && !"ENTITY".equals(stringOf(gaze.getAsJsonObject("target"), "kind"))) {
                        throw new AssertionError("a gaze hit must name a block or an entity: " + gaze);
                    }

                    JsonObject moved = resultOf(callPaced(tool("entity.move"),
                            args("body", first, "x", named[0] + 0.5D, "y", named[1] + 1.0D, "z", named[2] + 0.5D,
                                    "dimension", firstAt.dimension()),
                            caller, ToolSide.CLIENT, MINE_BREAK_TIMEOUT_SECONDS));
                    String walkOutcome = stringOf(moved, "outcome");
                    if (!"DONE".equals(walkOutcome) && !"NO_EFFECT".equals(walkOutcome)) {
                        throw new AssertionError("the first body could not walk to the named ground " + describe(named)
                                + ": " + moved);
                    }
                    ActorPosition landed = AcceptanceEnvironment.awaitLanding(first);
                    double toNamed = Math.sqrt(Math.pow(landed.x() - (named[0] + 0.5D), 2.0D)
                            + Math.pow(landed.z() - (named[2] + 0.5D), 2.0D));
                    if (toNamed > 2.5D) {
                        throw new AssertionError("the body ended " + toNamed + " blocks from the named ground "
                                + describe(named) + ", at " + describe(new int[]{(int) Math.floor(landed.x()),
                                (int) Math.floor(landed.y()), (int) Math.floor(landed.z())}));
                    }
                    return "verified ground " + describe(near) + " for one body, " + describe(own) + " and "
                            + describe(named) + " for the second, and a walk to " + describe(named);
                });
    }

    /** The block a body stands on; a superflat world puts ground there, so no case has to place one. */
    private static int[] groundUnder(ActorPosition at) {
        return new int[]{(int) Math.floor(at.x()), (int) Math.floor(at.y()) - 1, (int) Math.floor(at.z())};
    }

    /** A second ground block beside the body, chosen from the four horizontal neighbours. */
    private static int[] groundNear(String body, ToolCaller reader, int[] own) throws Exception {
        for (int[] offset : PERCEPTION_SPOTS) {
            int[] spot = {own[0] + offset[0], own[1], own[2] + offset[2]};
            String block = bodyBlockAt(body, reader, spot);
            if (!"minecraft:air".equals(block) && block.equals(bodyBlockAt(body, reader, own))) {
                return spot;
            }
        }
        throw new ToolExercises.NotApplicable("no second ground block beside the body");
    }

    private static JsonObject scanOf(ToolCaller caller, String body, String block, int radius) throws Exception {
        JsonObject result = resultOf(callPaced(tool("entity.scan"),
                args("body", body, "blocks", block, "radius", radius, "limit", 8),
                caller, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS));
        if (result.getAsJsonObject("blockCoverage") == null || result.getAsJsonArray("blocks") == null) {
            throw new AssertionError("a scan without coverage or hits cannot be read: " + result);
        }
        return result;
    }
    /**
     * The scans a caller actually asks for, priced and explained, without freezing the server.
     *
     * <p>The numbers are recorded rather than asserted against a threshold: what matters to the design is that a
     * bounded scan answers, says how much it examined, and leaves the server able to run the next call. A hard limit
     * tuned on one machine would be a false promise on another.</p>
     */
    private static AcceptanceCase boundedScansReportTheirCost() {
        return receiptCase("ACC-PER-2", "bounded scans report their cost and do not block the following call",
                (fixtures, caller, body, at) -> {
                    StringBuilder notes = new StringBuilder();
                    long empty = timedScan(caller, body, args("body", body, "blocks", "minecraft:diamond_ore",
                            "radius", 16, "limit", 16), page -> {
                        if (!page.getAsJsonArray("blocks").isEmpty()) {
                            throw new AssertionError("a superflat world has no diamond ore under a body");
                        }
                    }, notes, "empty");
                    long dense = timedScan(caller, body, args("body", body, "blocks", "minecraft:grass_block",
                            "radius", 8, "limit", 64), page -> {
                        if (page.getAsJsonArray("blocks").isEmpty()) {
                            throw new AssertionError("a flat world has grass under a body: " + page);
                        }
                    }, notes, "dense");
                    long after = timedScan(caller, body, args("body", body, "blocks", "minecraft:grass_block",
                            "radius", 2, "limit", 4), ignored -> { }, notes, "follow-up");
                    if (empty > 5_000L || dense > 5_000L || after > 5_000L) {
                        throw new AssertionError("a bounded scan took too long to answer: " + notes);
                    }
                    return notes.toString();
                });
    }

    /** Times one scan, checks its coverage is reported, and keeps the numbers for the receipt line. */
    private static long timedScan(ToolCaller caller, String body, JsonObject arguments,
                                  java.util.function.Consumer<JsonObject> verify, StringBuilder notes, String label)
            throws Exception {
        long started = System.nanoTime();
        JsonObject envelope = callPaced(tool("entity.scan"), arguments, caller, ToolSide.CLIENT,
                MINE_CALL_TIMEOUT_SECONDS);
        long elapsed = (System.nanoTime() - started) / 1_000_000L;
        if (!okOf(envelope)) {
            throw new AssertionError(label + " scan failed: " + shortEnvelope(envelope));
        }
        JsonObject result = resultOf(envelope);
        verify.accept(result);
        JsonObject coverage = result.getAsJsonObject("blockCoverage");
        if (coverage == null || "UNKNOWN".equals(stringOf(coverage, "status"))) {
            throw new AssertionError(label + " scan did not report its coverage: " + envelope);
        }
        notes.append(label).append(' ').append(elapsed).append("ms, ")
                .append(stringOf(coverage, "status")).append(", candidates ")
                .append(intOf(coverage, "candidatesExamined")).append(" of ")
                .append(intOf(coverage, "candidateBudget")).append(", returned ")
                .append(result.getAsJsonArray("blocks").size()).append("; ");
        return elapsed;
    }




    private static boolean anySpot(JsonArray hits, int[] spot) {
        for (var hit : hits) {
            if (sameSpot(hit.getAsJsonObject(), spot)) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameSpot(JsonObject hit, int[] spot) {
        return intOf(hit, "x") == spot[0] && intOf(hit, "y") == spot[1] && intOf(hit, "z") == spot[2];
    }

    private static double doubleOf(JsonObject object, String field) {
        return object != null && object.has(field) ? object.get(field).getAsDouble() : 0.0D;
    }

    // ---------------------------------------------------------------- ACC-MINE-1: mining results and long-action wait

    /** A break is timed in server ticks and a hand-over waits on the authoritative side; neither fits a query budget. */
    private static final long MINE_CALL_TIMEOUT_SECONDS = 25L;

    /** Let the tool report its own timeout before the bench gives up on delivery. */
    private static final long MINE_BREAK_TIMEOUT_SECONDS = ActionWaits.MINE.waitSeconds() + CALL_TIMEOUT_SECONDS;

    /**
     * The radius the body sweeps before and after a break.
     *
     * <p>Before, so whatever an earlier case left lying around is out of the way; after, so what goes into the
     * inventory can only be this break's drop. A case that skipped the sweep would be reporting the world's litter as
     * its evidence.</p>
     */
    private static final int MINE_SWEEP_RADIUS = 4;

    /**
     * Air positions searched for the block this case breaks, nearest first: feet level before head level.
     *
     * <p>Nothing goes under the body. A hole it dug itself is a hole the next run trips over, and a block beside it
     * proves the same property without changing the floor.</p>
     */
    private static final int[][] MINE_SPOT_OFFSETS = {
            {1, 0, 0}, {0, 0, 1}, {-1, 0, 0}, {0, 0, -1},
            {1, 1, 0}, {0, 1, 1}, {-1, 1, 0}, {0, 1, -1},
            {2, 0, 0}, {-2, 0, 0}, {0, 0, 2}, {0, 0, -2}};

    /**
     * Air positions searched for the chest a tool travels through, around the player.
     *
     * <p>Two blocks out at least: the fixture body stands beside the player, and a chest placed inside a body is a
     * suffocation, not a fixture.</p>
     */
    private static final int[][] CHEST_SPOT_OFFSETS = {
            {2, 0, 0}, {-2, 0, 0}, {0, 0, 2}, {0, 0, -2},
            {2, 0, 1}, {-2, 0, 1}, {2, 0, -1}, {-2, 0, -1},
            {0, 1, 2}, {0, 1, -2}, {2, 1, 0}, {-2, 1, 0}};

    /**
     * A body's mining drop is rolled from the tool in its hand, not from an empty one, and a long break returns its
     * completed action receipt before the caller's wait expires.
     *
     * <p>Breaking a block through the vanilla drop path rolls that block's loot table with a tool stack, and rolling
     * it with an <em>empty</em> stack silently throws away everything the tool carries: Silk Touch yields cobblestone
     * instead of stone, Fortune does nothing, and a sword harvests a block it has no business harvesting. The defect
     * is invisible to every query-level case — the block does break, and the block id is right — so it takes a body,
     * a real tool and a real drop to see it.</p>
     *
     * <p>The silk-touch pickaxe is enchanted through {@code server.enchant} while the player holds it. The slow break
     * uses an unenchanted iron pickaxe on obsidian, which takes about 42 seconds at the normal server tick rate.
     * Every target is placed in an empty position within reach, so the case does not depend on nearby terrain.</p>
     *
     * <p>The slow break runs inside a workflow whose declared estimate is deliberately short. Its receipt must
     * survive the ordinary tool timeout even when the server tick rate varies.</p>
     */
    private static AcceptanceCase bodyMiningDropsFollowTheHeldTool() {
        final String id = "ACC-MINE-1";
        final String title = "body mining follows the held tool and returns a receipt after a long break";
        return AcceptanceCase.of(id, title, () -> {
            String playerId = localPlayerId();
            if (playerId == null) {
                return AcceptanceOutcome.skip(id, title, "no world is loaded, so there is no body to mine with");
            }
            if (!TianshuTools.serverAvailable()) {
                return AcceptanceOutcome.skip(id, title,
                        "the body tools act on the authoritative side, and this client has no server behind it");
            }
            EntitySpawnPort spawn = TianshuRuntimePorts.find(EntitySpawnPort.class).orElse(null);
            if (spawn == null) {
                return AcceptanceOutcome.skip(id, title,
                        "no spawn port on this side: the port belongs to the authoritative side of a session");
            }
            for (ToolId needed : List.of(tool("entity.mine"), tool("entity.inventory"), tool("entity.item.inspect"),
                    tool("entity.equip"), tool("entity.transfer"), tool("entity.pickup"), tool("entity.block.inspect"),
                    tool("container.transfer"), tool("inventory.inspect"), tool("server.setblock"),
                    tool("server.give"), tool("server.enchant"))) {
                if (!offered(needed)) {
                    return notOfferedHere(id, title, needed);
                }
            }
            GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (pose == null || pose.dimensionId().isBlank()) {
                return AcceptanceOutcome.skip(id, title, "the client is in no dimension the bench can read");
            }
            ToolCaller operator = ToolCaller.player(playerId, true);
            ToolCaller agent = ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL);
            EntityActor body;
            try {
                body = AcceptanceEnvironment.readServer(() -> spawn.spawn(LabModuleRegistration.MOD_ID, "custom",
                                new ActorPosition(pose.dimensionId(), Math.floor(pose.x()) + 1.5D, pose.y() + 1.0D,
                                        Math.floor(pose.z()) + 0.5D)))
                        .get(MINE_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (Exception refused) {
                return AcceptanceOutcome.skip(id, title, "the bench could not spawn a body here: " + reasonOf(refused));
            }
            int[] stone = null;
            int[] chest = null;
            try {
                ActorPosition standing;
                try {
                    standing = AcceptanceEnvironment.awaitLanding(body.id());
                } catch (Exception notLanding) {
                    return AcceptanceOutcome.skip(id, title,
                            "the fixture body never landed, so nothing is within its reach: " + reasonOf(notLanding));
                }
                int feetX = (int) Math.floor(standing.x());
                int feetY = (int) Math.floor(standing.y());
                int feetZ = (int) Math.floor(standing.z());
                stone = airSpotAround(body.id(), agent, feetX, feetY, feetZ, MINE_SPOT_OFFSETS, null, pose);
                if (stone == null) {
                    return AcceptanceOutcome.skip(id, title,
                            "every position within the body's reach is occupied, so the bench cannot place its stone");
                }
                int[] nearPlayer = airSpotAround(body.id(), agent, (int) Math.floor(pose.x()),
                        (int) Math.floor(pose.y()), (int) Math.floor(pose.z()), CHEST_SPOT_OFFSETS, stone, null);
                if (nearPlayer == null) {
                    return AcceptanceOutcome.skip(id, title,
                            "no free position near the player for the chest a tool is handed through");
                }
                chest = nearPlayer;
                placeBlock(operator, chest, "minecraft:chest");

                // ---- half one: a silk-touch pickaxe must drop the block itself
                int silkSlot = stockTool(playerId, body.id(), operator, agent, chest,
                        "minecraft:diamond_pickaxe", "minecraft:silk_touch");
                JsonObject silkItem = bodyItem(body.id(), silkSlot, agent);
                if (!"minecraft:diamond_pickaxe".equals(stringOf(silkItem, "itemId"))
                        || !enchantedWith(silkItem, "minecraft:silk_touch")) {
                    throw new BenchRefusal("the body did not end up holding a silk-touch pickaxe: " + silkItem);
                }
                placeStone(operator, body.id(), agent, stone);
                pickup(body.id(), agent, MINE_SWEEP_RADIUS);
                int stoneBefore = countOf(bodyInventoryView(body.id(), agent), "minecraft:stone");
                int cobbleBefore = countOf(bodyInventoryView(body.id(), agent), "minecraft:cobblestone");
                JsonObject silkMine = breakBlockWith(body.id(), agent, stone);
                settle();
                List<String> silkDrops = pickedStacks(pickup(body.id(), agent, MINE_SWEEP_RADIUS));
                JsonObject silkInventory = bodyInventoryView(body.id(), agent);
                int stoneAfter = countOf(silkInventory, "minecraft:stone");
                int cobbleAfter = countOf(silkInventory, "minecraft:cobblestone");
                if (!silkDrops.equals(List.of("minecraft:stone x1"))
                        || stoneAfter != stoneBefore + 1 || cobbleAfter != cobbleBefore) {
                    return AcceptanceOutcome.fail(id, title,
                            "a silk-touch pickaxe broke " + describe(stone) + " and the drop was not the block itself:"
                                    + " picked=" + silkDrops
                                    + " stone=" + stoneBefore + "->" + stoneAfter
                                    + " cobblestone=" + cobbleBefore + "->" + cobbleAfter
                                    + " (mine=" + shortEnvelope(silkMine) + ")");
                }

                // ---- half two: a sword is not the tool for stone, so it must drop nothing at all
                int swordSlot = stockTool(playerId, body.id(), operator, agent, chest,
                        "minecraft:iron_sword", null);
                JsonObject swordItem = bodyItem(body.id(), swordSlot, agent);
                if (!"minecraft:iron_sword".equals(stringOf(swordItem, "itemId"))) {
                    throw new BenchRefusal("the body did not end up holding a sword: " + swordItem);
                }
                placeStone(operator, body.id(), agent, stone);
                pickup(body.id(), agent, MINE_SWEEP_RADIUS);
                int stoneBeforeSword = countOf(bodyInventoryView(body.id(), agent), "minecraft:stone");
                int cobbleBeforeSword = countOf(bodyInventoryView(body.id(), agent), "minecraft:cobblestone");
                JsonObject swordMine = breakBlockWith(body.id(), agent, stone);
                settle();
                List<String> swordDrops = pickedStacks(pickup(body.id(), agent, MINE_SWEEP_RADIUS));
                JsonObject swordInventory = bodyInventoryView(body.id(), agent);
                int stoneAfterSword = countOf(swordInventory, "minecraft:stone");
                int cobbleAfterSword = countOf(swordInventory, "minecraft:cobblestone");
                if (!swordDrops.isEmpty()
                        || stoneAfterSword != stoneBeforeSword || cobbleAfterSword != cobbleBeforeSword) {
                    return AcceptanceOutcome.fail(id, title,
                            "a sword broke " + describe(stone) + " and the world still dropped something:"
                                    + " picked=" + swordDrops
                                    + " stone=" + stoneBeforeSword + "->" + stoneAfterSword
                                    + " cobblestone=" + cobbleBeforeSword + "->" + cobbleAfterSword
                                    + " (mine=" + shortEnvelope(swordMine) + ")");
                }

                // ---- slow break: a clean iron pickaxe takes about 42 seconds to break obsidian without harvesting it
                int ironPickSlot = stockTool(playerId, body.id(), operator, agent, chest,
                        "minecraft:iron_pickaxe", null);
                JsonObject ironPick = bodyItem(body.id(), ironPickSlot, agent);
                if (!"minecraft:iron_pickaxe".equals(stringOf(ironPick, "itemId"))
                        || !hasNoEnchantments(ironPick)) {
                    throw new BenchRefusal("the body did not receive an unenchanted iron pickaxe: " + ironPick);
                }
                placeBlock(operator, stone, "minecraft:obsidian");
                if (!"minecraft:obsidian".equals(bodyBlockAt(body.id(), agent, stone))) {
                    throw new BenchRefusal("the obsidian this case placed never read back as obsidian");
                }
                var plan = miningPlan(body.id(), stone);
                long startedAt = System.nanoTime();
                var slowMine = AcceptanceEnvironment.readServer(() ->
                        WorkflowExecutor.run(plan, agent, ToolSide.SERVER, null))
                        .get(MINE_BREAK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
                if (!slowMine.completed()) {
                    return AcceptanceOutcome.fail(id, title, "the mining workflow returned "
                            + slowMine.errorCode() + " after " + elapsedMillis + " ms: " + slowMine.failure());
                }
                JsonObject slowReceipt = bodyReceipt(slowMine.outputs(), body.id(), "DONE");
                JsonArray changes = slowReceipt.getAsJsonArray("blocks");
                boolean blockChanged = changes != null && changes.size() == 1;
                if (blockChanged) {
                    JsonObject change = changes.get(0).getAsJsonObject();
                    blockChanged = change.get("x").getAsInt() == stone[0]
                            && change.get("y").getAsInt() == stone[1]
                            && change.get("z").getAsInt() == stone[2]
                            && "minecraft:obsidian".equals(stringOf(change, "before"))
                            && "minecraft:air".equals(stringOf(change, "after"));
                }
                String finalBlock = bodyBlockAt(body.id(), agent, stone);
                if (elapsedMillis <= ToolPolicy.DEFAULT_TIMEOUT_MILLIS
                        || !blockChanged || !"minecraft:air".equals(finalBlock)) {
                    return AcceptanceOutcome.fail(id, title, "the obsidian break took " + elapsedMillis
                            + " ms, blockChanged=" + blockChanged + ", finalBlock=" + finalBlock
                            + ", receipt=" + slowReceipt);
                }
                return AcceptanceOutcome.pass(id, title,
                        "silk-touch pickaxe on " + describe(stone) + " dropped " + silkDrops
                                + "; a sword on the same block dropped " + swordDrops
                                + "; unenchanted iron pickaxe broke obsidian in " + elapsedMillis + " ms"
                                + " with a matching DONE receipt");
            } catch (BenchRefusal notBuildable) {
                return AcceptanceOutcome.skip(id, title, notBuildable.getMessage());
            } finally {
                // The bench puts the world back the way it found it, in the order the fixtures depend on each other.
                if (chest != null) {
                    drainChestQuietly(playerId, operator, chest);
                }
                releaseBodyQuietly(spawn, body.id());
                if (stone != null) {
                    setBlockQuietly(operator, stone, "minecraft:air");
                }
                if (chest != null) {
                    setBlockQuietly(operator, chest, "minecraft:air");
                }
            }
        });
    }

    private static WorkflowDeclaration miningPlan(String body, int[] spot) {
        var mine = WorkflowStep.of("mine", "minecraft:entity.mine")
                .withArgs(toolArgs("body", body, "x", spot[0], "y", spot[1], "z", spot[2]))
                .costing(Math.toIntExact(CALL_TIMEOUT_SECONDS));
        return new WorkflowDeclaration(CapabilityId.of(LabModuleRegistration.MOD_ID, "acceptance.mine"),
                "Break the test block and return the action receipt.", List.of(), List.of(mine),
                Map.of("report", WorkflowValue.nodeField("mine", "report")),
                mine.expectedSeconds(), true, ActorRef.Kind.BODY);
    }

    /**
     * A precondition this bench could not build.
     *
     * <p>Thrown by the fixtures, never by an assertion: a session whose player has no main hand the bench can reach,
     * or a container that refuses the hand-over, says nothing about whether the drop path is right. The case turns
     * this into a skip with the reason, which is what the report needs to stay honest.</p>
     */
    private static final class BenchRefusal extends Exception {
        BenchRefusal(String reason) {
            super(reason);
        }
    }

    /**
     * Puts one item into a body's main hand through the chest route the tool examples already use.
     *
     * <p>No tool hands an item from a player to a body directly, so it goes player → chest → body, one slot pair at a
     * time. The item is parked in the player's hotbar slot zero before it is enchanted, because
     * {@code server.enchant} works on the main hand and no tool changes the selected slot: emptying slot zero and
     * giving the item afterwards is how the hand comes to hold it. The body's copy is read from the authoritative
     * side afterwards, so the check does not race the client's inventory sync.</p>
     *
     * @return the body slot now holding the tool, which is also its main hand
     */
    private static int stockTool(String playerId, String bodyId, ToolCaller operator, ToolCaller agent, int[] chest,
                                 String itemId, String enchantment) throws Exception {
        JsonObject given = callPaced(tool("server.give"), toolArgs("item", itemId, "count", 1), operator,
                ToolSide.SERVER, MINE_CALL_TIMEOUT_SECONDS);
        if (!okOf(given)) {
            throw new BenchRefusal("server.give could not hand the player a " + itemId + ": "
                    + codeOf(given) + " " + detail(given));
        }
        int held = waitForPlayerSlot(playerId, itemId);
        if (held < 0) {
            throw new BenchRefusal("the player never received the " + itemId + " this case gave it");
        }
        if (held != 0) {
            int evicted = countInSlot(playerInventoryView(playerId), 0);
            if (evicted > 0) {
                transferThroughChest(operator, chest, 1, 0, evicted, false);
            }
            transferThroughChest(operator, chest, 2, held, 1, false);
            transferThroughChest(operator, chest, 2, 0, 1, true);
        }
        settle();
        JsonObject atZero = playerInventoryView(playerId);
        if (!itemId.equals(itemInSlot(atZero, 0))) {
            throw new BenchRefusal("the player's hotbar slot zero holds '" + itemInSlot(atZero, 0)
                    + "' instead of the " + itemId);
        }
        if (enchantment != null) {
            JsonObject enchanted = callPaced(tool("server.enchant"), toolArgs("enchantment", enchantment, "level", 1),
                    operator, ToolSide.SERVER, MINE_CALL_TIMEOUT_SECONDS);
            if (!okOf(enchanted)) {
                throw new BenchRefusal("server.enchant could not take the " + itemId + " in the player's main hand: "
                        + codeOf(enchanted) + " " + detail(enchanted));
            }
        }
        transferThroughChest(operator, chest, 0, 0, 1, false);
        int slot = freeSlotOf(bodyInventoryView(bodyId, agent));
        if (slot < 0) {
            throw new BenchRefusal("the body's inventory has no free slot for the " + itemId);
        }
        JsonObject received = callTool(tool("entity.transfer"), toolArgs("body", bodyId,
                "x", chest[0], "y", chest[1], "z", chest[2], "containerSlot", 0, "playerSlot", slot,
                "count", 1, "toPlayer", true), agent, ToolSide.SERVER, MINE_CALL_TIMEOUT_SECONDS);
        if (!okOf(received)) {
            throw new BenchRefusal("the body refused the " + itemId + " from the chest: "
                    + codeOf(received) + " " + detail(received));
        }
        JsonObject equipped = callTool(tool("entity.equip"), toolArgs("body", bodyId, "slot", slot), agent,
                ToolSide.SERVER, MINE_CALL_TIMEOUT_SECONDS);
        if (!okOf(equipped)) {
            throw new BenchRefusal("the body refused to take the " + itemId + " into its main hand: "
                    + codeOf(equipped) + " " + detail(equipped));
        }
        return slot;
    }

    /** Whether the body really holds the item this case put there, read from the authoritative side. */
    private static JsonObject bodyItem(String bodyId, int slot, ToolCaller agent) throws Exception {
        JsonObject read = callTool(tool("entity.item.inspect"), toolArgs("body", bodyId, "slot", slot), agent,
                ToolSide.SERVER, MINE_CALL_TIMEOUT_SECONDS);
        if (!okOf(read)) {
            throw new BenchRefusal("the body's slot " + slot + " could not be read: "
                    + codeOf(read) + " " + detail(read));
        }
        return resultOf(read);
    }

    /** Places the block the case breaks, and insists the world shows it afterwards. */
    private static void placeStone(ToolCaller operator, String bodyId, ToolCaller agent, int[] spot) throws Exception {
        placeBlock(operator, spot, "minecraft:stone");
        for (int attempt = 0; attempt < 5; attempt++) {
            if ("minecraft:stone".equals(bodyBlockAt(bodyId, agent, spot))) {
                return;
            }
            settle();
        }
        throw new BenchRefusal("the stone this case placed at " + describe(spot) + " never read back as stone");
    }

    /** Breaks one block as the body and insists the break finished, naming the block when it did not. */
    private static JsonObject breakBlockWith(String bodyId, ToolCaller agent, int[] spot) throws Exception {
        JsonObject mined = callTool(tool("entity.mine"), toolArgs("body", bodyId,
                "x", spot[0], "y", spot[1], "z", spot[2]), agent, ToolSide.SERVER, MINE_BREAK_TIMEOUT_SECONDS);
        if (!okOf(mined)) {
            throw new BenchRefusal("the body could not break " + describe(spot) + ": "
                    + codeOf(mined) + " " + detail(mined));
        }
        String outcome = stringOf(resultOf(mined), "outcome");
        if (!"DONE".equals(outcome)) {
            throw new BenchRefusal("the break of " + describe(spot) + " answered " + outcome
                    + ": " + shortEnvelope(mined));
        }
        return mined;
    }

    /** Collects whatever the body can reach, and returns what it actually took. */
    private static JsonObject pickup(String bodyId, ToolCaller agent, int radius) throws Exception {
        JsonObject collected = callTool(tool("entity.pickup"), toolArgs("body", bodyId, "radius", radius), agent,
                ToolSide.SERVER, MINE_CALL_TIMEOUT_SECONDS);
        if (!okOf(collected)) {
            throw new BenchRefusal("the body could not collect what it broke: "
                    + codeOf(collected) + " " + detail(collected));
        }
        return collected;
    }

    /** The stacks a pickup collected, one {@code "id xN"} line each, which is exactly what the assertion quotes. */
    private static List<String> pickedStacks(JsonObject pickup) {
        List<String> stacks = new ArrayList<>();
        JsonElement items = resultOf(pickup).get("items");
        if (items == null || !items.isJsonArray()) {
            return stacks;
        }
        for (JsonElement entry : items.getAsJsonArray()) {
            if (!entry.isJsonObject()) {
                continue;
            }
            JsonObject stack = entry.getAsJsonObject();
            stacks.add(stringOf(stack, "itemId") + " x" + intOf(stack, "count"));
        }
        return stacks;
    }

    /** Places one block through the server action, which is the only path that needs no item in anyone's hand. */
    private static void placeBlock(ToolCaller operator, int[] spot, String blockId) throws Exception {
        JsonObject placed = callPaced(tool("server.setblock"), toolArgs("x", spot[0], "y", spot[1], "z", spot[2],
                "block", blockId), operator, ToolSide.SERVER, MINE_CALL_TIMEOUT_SECONDS);
        if (!okOf(placed)) {
            throw new BenchRefusal("server.setblock could not place " + blockId + " at " + describe(spot) + ": "
                    + codeOf(placed) + " " + detail(placed));
        }
    }

    /** Only out-of-bounds probes may count as a missing fixture. Access and other failures must surface. */
    private static String bodyBlockAt(String bodyId, ToolCaller agent, int[] spot) throws Exception {
        return ToolExercises.bodyBlockAtOrNothing(bodyId, spot[0], spot[1], spot[2], agent);
    }

    /**
     * The first air position among {@code offsets} from a point, or {@code null} when they are all occupied.
     *
     * @param player when given, a position the player's own pickup radius can reach is refused: a drop the player
     *               collects on the next tick is a drop this case can never read back from the body
     */
    private static int[] airSpotAround(String bodyId, ToolCaller agent, int x, int y, int z, int[][] offsets,
                                       int[] avoid, GamePlayerPose player) throws Exception {
        for (int[] offset : offsets) {
            int[] candidate = {x + offset[0], y + offset[1], z + offset[2]};
            if (avoid != null && candidate[0] == avoid[0] && candidate[1] == avoid[1] && candidate[2] == avoid[2]) {
                continue;
            }
            if (player != null && !awayFromPlayer(candidate, player)) {
                continue;
            }
            if ("minecraft:air".equals(bodyBlockAt(bodyId, agent, candidate))) {
                return candidate;
            }
        }
        return null;
    }

    /** Whether a block sits far enough out that the player standing there cannot take its drop first. */
    private static boolean awayFromPlayer(int[] spot, GamePlayerPose player) {
        double dx = spot[0] + 0.5D - player.x();
        double dz = spot[2] + 0.5D - player.z();
        return dx * dx + dz * dz >= 2.6D * 2.6D;
    }

    /** One slot pair of the player-side transfer, which is how a tool reaches the chest and comes back out. */
    private static JsonObject transferThroughChest(ToolCaller operator, int[] chest, int containerSlot, int playerSlot,
                                                   int count, boolean toPlayer) throws Exception {
        JsonObject moved = callPaced(tool("container.transfer"), toolArgs("x", chest[0], "y", chest[1], "z", chest[2],
                        "containerSlot", containerSlot, "playerSlot", playerSlot, "count", count, "toPlayer", toPlayer),
                operator, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS);
        if (!okOf(moved)) {
            throw new BenchRefusal("container.transfer (" + (toPlayer ? "chest to player" : "player to chest")
                    + ", container slot " + containerSlot + ", player slot " + playerSlot + ") refused: "
                    + codeOf(moved) + " " + detail(moved));
        }
        return moved;
    }

    /** The player's own inventory view; a body's inventory is a different read, taken on the server. */
    private static JsonObject playerInventoryView(String playerId) throws Exception {
        JsonObject envelope = callTool(tool("inventory.inspect"), new JsonObject(),
                ToolCaller.player(playerId, true), ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS);
        if (!okOf(envelope)) {
            throw new BenchRefusal("the player's inventory could not be read: "
                    + codeOf(envelope) + " " + detail(envelope));
        }
        return resultOf(envelope);
    }

    private static JsonObject bodyInventoryView(String bodyId, ToolCaller agent) throws Exception {
        JsonObject envelope = callTool(tool("entity.inventory"), toolArgs("body", bodyId), agent,
                ToolSide.SERVER, MINE_CALL_TIMEOUT_SECONDS);
        if (!okOf(envelope)) {
            throw new BenchRefusal("the body's inventory could not be read: "
                    + codeOf(envelope) + " " + detail(envelope));
        }
        return resultOf(envelope);
    }

    /** Waits for the client's copy of the player inventory to show the stack the server just gave. */
    private static int waitForPlayerSlot(String playerId, String itemId) throws Exception {
        for (int attempt = 0; attempt < 10; attempt++) {
            int slot = slotOf(playerInventoryView(playerId), itemId);
            if (slot >= 0) {
                return slot;
            }
            settle();
        }
        return -1;
    }

    /**
     * The carried entries, which are the ones with a container slot to name.
     *
     * <p>Worn items are reported by equipment position, not by index, so they are not part of this list: a caller
     * looking for "which slot holds the axe" cannot address one by name.</p>
     */
    private static JsonArray carriedEntries(JsonObject inventoryView) {
        JsonArray carried = new JsonArray();
        for (String group : new String[] {"hotbar", "backpack"}) {
            JsonElement entries = inventoryView.get(group);
            if (entries != null && entries.isJsonArray()) {
                entries.getAsJsonArray().forEach(carried::add);
            }
        }
        return carried;
    }

    /** The first slot holding {@code itemId}, or -1. */
    private static int slotOf(JsonObject inventoryView, String itemId) {
        for (JsonElement entry : carriedEntries(inventoryView)) {
            if (!entry.isJsonObject()) {
                continue;
            }
            JsonObject slot = entry.getAsJsonObject();
            JsonObject at = slot.getAsJsonObject("at");
            if (itemId.equals(stringOf(slot, "itemId")) && intOf(slot, "count") > 0
                    && at != null && at.has("index")) {
                return at.get("index").getAsInt();
            }
        }
        return -1;
    }

    /** What one slot holds, or an empty string when it is empty. */
    private static String itemInSlot(JsonObject inventoryView, int wanted) {
        for (JsonElement entry : carriedEntries(inventoryView)) {
            if (!entry.isJsonObject()) {
                continue;
            }
            JsonObject slot = entry.getAsJsonObject();
            if (slotIndex(slot) == wanted) {
                return stringOf(slot, "itemId");
            }
        }
        return "";
    }

    private static int countInSlot(JsonObject inventoryView, int wanted) {
        for (JsonElement entry : carriedEntries(inventoryView)) {
            if (!entry.isJsonObject()) {
                continue;
            }
            JsonObject slot = entry.getAsJsonObject();
            if (slotIndex(slot) == wanted) {
                return intOf(slot, "count");
            }
        }
        return 0;
    }

    /** How many of {@code itemId} an inventory view holds in total. */
    private static int countOf(JsonObject inventoryView, String itemId) {
        int total = 0;
        for (JsonElement entry : carriedEntries(inventoryView)) {
            if (!entry.isJsonObject()) {
                continue;
            }
            JsonObject slot = entry.getAsJsonObject();
            if (itemId.equals(stringOf(slot, "itemId"))) {
                total += intOf(slot, "count");
            }
        }
        return total;
    }

    /** The first inventory slot that holds nothing, in the range the tools address, or -1. */
    private static int freeSlotOf(JsonObject inventoryView) {
        Set<Integer> taken = new TreeSet<>();
        for (JsonElement entry : carriedEntries(inventoryView)) {
            if (entry.isJsonObject()) {
                taken.add(slotIndex(entry.getAsJsonObject()));
            }
        }
        for (int slot = 0; slot < 36; slot++) {
            if (!taken.contains(slot)) {
                return slot;
            }
        }
        return -1;
    }

    /** The container slot an entry sits in, or -1 for an entry that is worn rather than carried. */
    private static int slotIndex(JsonObject entry) {
        JsonObject at = entry.getAsJsonObject("at");
        return at != null && at.has("index") ? at.get("index").getAsInt() : -1;
    }

    /** Whether a stack read reports {@code enchantment}; the read spells each one as {@code "id level"}. */
    private static boolean enchantedWith(JsonObject item, String enchantment) {
        JsonElement list = item.get("enchantments");
        if (list == null || !list.isJsonArray()) {
            return false;
        }
        for (JsonElement one : list.getAsJsonArray()) {
            if (one.isJsonPrimitive() && one.getAsString().startsWith(enchantment)) {
                return true;
            }
        }
        return false;
    }

    /** An item inspection explicitly reports an empty enchantment list for a clean stack. */
    private static boolean hasNoEnchantments(JsonObject item) {
        JsonElement list = item.get("enchantments");
        return list != null && list.isJsonArray() && list.getAsJsonArray().isEmpty();
    }

    /** Puts the chest's contents back in the player's inventory before the chest is taken out of the world. */
    private static void drainChestQuietly(String playerId, ToolCaller operator, int[] chest) {
        try {
            // Only the slots this case ever fills: the ferry slots for the tool and the evicted hotbar stack.
            for (int containerSlot = 0; containerSlot < 4; containerSlot++) {
                int target = freeSlotOf(playerInventoryView(playerId));
                if (target < 0) {
                    return;
                }
                callPaced(tool("container.transfer"), toolArgs("x", chest[0], "y", chest[1], "z", chest[2],
                                "containerSlot", containerSlot, "playerSlot", target, "count", 64, "toPlayer", true),
                        operator, ToolSide.CLIENT, MINE_CALL_TIMEOUT_SECONDS);
            }
        } catch (Exception ignored) {
            // A chest that could not be emptied leaves with its contents; those are only what this case moved.
        }
    }

    /** Best-effort world restore: a fixture that could not be put back must not turn the verdict into a crash. */
    private static void setBlockQuietly(ToolCaller operator, int[] spot, String blockId) {
        try {
            callPaced(tool("server.setblock"), toolArgs("x", spot[0], "y", spot[1], "z", spot[2], "block", blockId),
                    operator, ToolSide.SERVER, MINE_CALL_TIMEOUT_SECONDS);
        } catch (Exception ignored) {
            // The next run's fixture does not depend on this block, and BenchBodies.sweep cleans the body up.
        }
    }

    private static void releaseBodyQuietly(EntitySpawnPort spawn, String bodyId) {
        try {
            AcceptanceEnvironment.readServer(() -> spawn.release(LabModuleRegistration.MOD_ID, bodyId))
                    .get(MINE_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // BenchBodies.sweep at the start of the next run exists for exactly this leftover.
        }
    }

    /** A tool call on one side, with a budget the world work needs instead of the query budget. */
    private static JsonObject callTool(ToolId id, JsonObject arguments, ToolCaller caller, ToolSide side, long seconds)
            throws Exception {
        CompletableFuture<JsonObject> future;
        try {
            future = AcceptanceEnvironment.onSide(side, () -> TianshuTools.callJson(id, arguments, caller, side));
        } catch (java.util.concurrent.TimeoutException dispatchTimeout) {
            throw new IllegalStateException("could not dispatch " + id + " to the " + side + " thread",
                    dispatchTimeout);
        }
        if (future == null) {
            throw new IllegalStateException("the tool dispatcher returned no future for " + id);
        }
        return future.get(seconds, TimeUnit.SECONDS);
    }

    /**
     * A call that waits out the player's rate limit instead of failing on it.
     *
     * <p>The limiter is a real gate for player-driven calls — a couple of writes a second — and the fixture's
     * hand-overs are exactly those writes. Waiting for the bucket is the honest answer; reporting the platform
     * refusing its own bench is not.</p>
     */
    private static JsonObject callPaced(ToolId id, JsonObject arguments, ToolCaller caller, ToolSide side,
                                        long seconds) throws Exception {
        JsonObject answer = null;
        for (int attempt = 0; attempt < 6; attempt++) {
            answer = callTool(id, arguments, caller, side, seconds);
            if (!"RATE_LIMITED".equals(codeOf(answer))) {
                return answer;
            }
            Thread.sleep(700L);
        }
        return answer;
    }

    /** Lets the world catch up with an action before the bench reads it back; never asserts anything itself. */
    private static void settle() {
        try {
            Thread.sleep(120L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static ToolId tool(String name) {
        return ToolId.of("minecraft", name);
    }

    private static JsonObject toolArgs(Object... pairs) {
        JsonObject arguments = new JsonObject();
        for (int index = 0; index + 1 < pairs.length; index += 2) {
            String name = String.valueOf(pairs[index]);
            Object value = pairs[index + 1];
            if (value instanceof Number number) {
                arguments.addProperty(name, number);
            } else if (value instanceof Boolean flag) {
                arguments.addProperty(name, flag);
            } else {
                arguments.addProperty(name, String.valueOf(value));
            }
        }
        return arguments;
    }

    private static JsonObject resultOf(JsonObject envelope) {
        JsonElement result = envelope == null ? null : envelope.get("result");
        if (result == null || !result.isJsonObject()) {
            throw new IllegalStateException("no result object in " + shortEnvelope(envelope));
        }
        return result.getAsJsonObject();
    }

    private static String stringOf(JsonObject object, String field) {
        JsonElement value = object.get(field);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    private static int intOf(JsonObject object, String field) {
        JsonElement value = object.get(field);
        return value != null && value.isJsonPrimitive() ? value.getAsInt() : 0;
    }

    private static String describe(int[] spot) {
        return spot[0] + "," + spot[1] + "," + spot[2];
    }

    /** Whether an envelope says the call succeeded; a missing flag is not a success. */
    private static boolean okOf(JsonObject envelope) {
        return envelope != null && envelope.has("ok") && envelope.get("ok").getAsBoolean();
    }

    private static String codeOf(JsonObject envelope) {
        JsonElement code = envelope == null ? null : envelope.get(CODE);
        return code != null && code.isJsonPrimitive() ? code.getAsString() : String.valueOf(envelope);
    }

    private static String messageOf(JsonObject envelope) {
        JsonElement message = envelope == null ? null : envelope.get(MESSAGE);
        return message != null && message.isJsonPrimitive() ? message.getAsString() : String.valueOf(envelope);
    }

    private static JsonObject textEnvelope(String text) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("ok", true);
        envelope.addProperty("text", text);
        return envelope;
    }

    /** A tool that declares its argument object strict, so the validator has something unambiguous to answer. */
    private static final class StrictProbeTool implements TianshuTool<JsonObject, JsonObject> {

        @Override
        public ToolId id() {
            return STRICT_PROBE;
        }

        @Override
        public ToolCategory category() {
            return ToolCategory.LOCAL;
        }

        @Override
        public String description() {
            return "Acceptance probe: a client tool whose argument object refuses undeclared fields.";
        }

        @Override
        public Type argsType() {
            return JsonObject.class;
        }

        @Override
        public Type resultType() {
            return JsonObject.class;
        }

        @Override
        public JsonObject argsSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            JsonObject properties = new JsonObject();
            JsonObject value = new JsonObject();
            value.addProperty("type", "string");
            properties.add("value", value);
            schema.add("properties", properties);
            schema.addProperty("additionalProperties", false);
            return schema;
        }

        @Override
        public CompletableFuture<JsonObject> invoke(ToolContext context, JsonObject args) {
            return CompletableFuture.completedFuture(new JsonObject());
        }
    }

    /** A plain client tool the agent-session cases can discover and call; removed again by the case. */
    private static final class SessionProbeTool implements TianshuTool<JsonObject, JsonObject> {

        @Override
        public ToolId id() {
            return SESSION_PROBE;
        }

        @Override
        public ToolCategory category() {
            return ToolCategory.LOCAL;
        }

        @Override
        public String description() {
            return "Acceptance probe: a client tool the agent session can discover and call.";
        }

        @Override
        public Type argsType() {
            return JsonObject.class;
        }

        @Override
        public Type resultType() {
            return JsonObject.class;
        }

        @Override
        public CompletableFuture<JsonObject> invoke(ToolContext context, JsonObject args) {
            JsonObject result = new JsonObject();
            result.addProperty("ok", true);
            return CompletableFuture.completedFuture(result);
        }
    }

    /**
     * The host runs an outside module's two lifecycle phases exactly once, in order.
     *
     * <p>What a module can honestly say about the host is what happened to it: how many times each phase ran and
     * whether {@code register} came first. Reading the host's own status table instead would test the table, not the
     * module's experience of being assembled.</p>
     */
    private static AcceptanceCase theHostAssemblesAnOutsideModuleOnce() {
        final String id = "ACC-HOST-1";
        final String title = "the host runs an outside module's register and start once, in that order, to the end";
        return AcceptanceCase.of(id, title, () -> {
            LabHostTrace host = AcceptanceEnvironment.host();
            if (host == null) {
                return AcceptanceOutcome.skip(id, title, "no module host in this process");
            }
            if (host.registerCalls() == 1 && host.registerCompleted()
                    && host.startCalls() == 1 && host.registerBeforeStart()) {
                return AcceptanceOutcome.pass(id, title, "register=1 (finished), start=1, register first");
            }
            return AcceptanceOutcome.fail(id, title, "register=" + host.registerCalls()
                    + " completed=" + host.registerCompleted()
                    + " start=" + host.startCalls() + " registerFirst=" + host.registerBeforeStart());
        });
    }

    /**
     * A module's capability is in the centre's registry under its own id, and a command it sends to that capability
     * comes back through the centre.
     *
     * <p>Sender and receiver are the same module on purpose: the check has to mean something with no other module
     * installed. What it locks is the path a module actually uses — declare a capability, see it registered, submit a
     * command, have the handler run — not the broker's internals.</p>
     */
    private static AcceptanceCase aModuleReachesItsOwnCapabilityThroughTheCentre() {
        final String id = "ACC-PRO-1";
        final String title = "a module's capability is registered under its id and a command to it is delivered";
        return AcceptanceCase.of(id, title, () -> {
            ModuleRuntimeAccess runtime = AcceptanceEnvironment.runtime();
            LabHostTrace host = AcceptanceEnvironment.host();
            if (runtime == null || host == null) {
                return AcceptanceOutcome.skip(id, title, "no module runtime in this process");
            }
            List<ProtocolCapabilityRegistration> registered =
                    runtime.capabilityRegistrations(LabProtocolAdapter.ECHO_CAPABILITY);
            if (registered.size() != 1) {
                return AcceptanceOutcome.fail(id, title, "providers=" + registered.size());
            }
            String owner = registered.get(0).moduleId();
            if (!LabProtocolAdapter.MODULE_ID.equals(owner)) {
                return AcceptanceOutcome.fail(id, title, "capability attributed to " + owner);
            }
            int before = host.echoDeliveries();
            String token = "probe-" + System.currentTimeMillis();
            host.echo(token);
            long deadline = System.currentTimeMillis() + CALL_TIMEOUT_SECONDS * 1000L;
            while (System.currentTimeMillis() < deadline
                    && (host.echoDeliveries() <= before || !token.equals(host.lastEcho()))) {
                try {
                    Thread.sleep(20L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (host.echoDeliveries() > before && token.equals(host.lastEcho())) {
                return AcceptanceOutcome.pass(id, title, "registered under " + owner + ", delivered "
                        + (host.echoDeliveries() - before) + " command(s)");
            }
            return AcceptanceOutcome.fail(id, title, "delivered=" + (host.echoDeliveries() - before)
                    + " lastEcho=" + host.lastEcho());
        });
    }

    /** A client tool that declares the FULL tier, so the tier filter has something real to hide. */
    private static final class FullProbeTool implements TianshuTool<JsonObject, JsonObject> {

        @Override
        public ToolId id() {
            return FULL_PROBE;
        }

        @Override
        public ToolCategory category() {
            return ToolCategory.LOCAL;
        }

        @Override
        public String description() {
            return "Acceptance probe: a client tool that declares the FULL tier.";
        }

        @Override
        public Type argsType() {
            return JsonObject.class;
        }

        @Override
        public Type resultType() {
            return JsonObject.class;
        }

        @Override
        public ToolAutonomy requiredAutonomy() {
            return ToolAutonomy.FULL;
        }

        @Override
        public CompletableFuture<JsonObject> invoke(ToolContext context, JsonObject args) {
            return CompletableFuture.completedFuture(new JsonObject());
        }
    }
}
