package com.rheinmetal.tianshu.neoforge.gametest;

import java.util.function.Consumer;

import com.mojang.serialization.MapCodec;
import com.rheinmetal.tianshu.mc.body.BodyPersistenceGameTests;
import com.rheinmetal.tianshu.mc.tool.BodyQueryGameTests;
import com.rheinmetal.tianshu.mc.tool.GeneratedChunkSearchGameTests;
import com.rheinmetal.tianshu.mc.tool.ItemStoreTransferGameTests;
import com.rheinmetal.tianshu.mc.tool.RecipeOutputsGameTests;
import net.minecraft.core.Holder;
import net.minecraft.gametest.framework.FunctionGameTestInstance;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInstance;
import net.minecraft.gametest.framework.TestData;
import net.minecraft.gametest.framework.TestEnvironmentDefinition;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Rotation;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;

/**
 * The game-side tests, registered the way 1.21.5 asks for them.
 *
 * <p>1.21.5 removed the annotation API: there is no {@code @GameTest} to scan for and no holder to name a
 * namespace. A test is now a registry entry, and NeoForge offers one window to add them —
 * {@link RegisterGameTestsEvent}. The body travels with the entry instead of living in the test-function
 * registry: these instances are registered in code and never loaded from data, so there is nothing for a
 * function key to resolve.</p>
 *
 * <p>This class lives in the {@code gametest} source set, which is only on the classpath of a gametest run, so
 * the mod constructor reaches it reflectively: a missing class simply means no tests, never a crash.</p>
 */
public final class TianshuTestFunctions {
    static final String MOD_ID = "tianshu_ferry";
    private static final Identifier PLAZA = Identifier.fromNamespaceAndPath(MOD_ID, "plaza");
    private static final Identifier MOVEMENT = Identifier.fromNamespaceAndPath(MOD_ID, "movement");
    private static final Identifier LONG_ROUTE = Identifier.fromNamespaceAndPath(MOD_ID, "long_route");

    private static final TianshuGameTests BASE = new TianshuGameTests();
    private static final RecipeOutputsGameTests RECIPE = new RecipeOutputsGameTests();
    private static final CarrierRegistrationGameTests CARRIER = new CarrierRegistrationGameTests();
    private static final ExternalBodyGameTests EXTERNAL = new ExternalBodyGameTests();
    private static final PlayerSupportGameTests PLAYER = new PlayerSupportGameTests();
    private static final BodyQueryGameTests QUERY = new BodyQueryGameTests();
    private static final BodyEventGameTests EVENT = new BodyEventGameTests();
    private static final HeldItemGameTests HELD = new HeldItemGameTests();

    public static void register(RegisterGameTestsEvent event) {
        // A bench environment that changes nothing: the tests set up what they need themselves, and a stray
        // weather or time rule would only make a failure harder to read.
        Holder<TestEnvironmentDefinition<?>> bench =
                event.registerEnvironment(Identifier.fromNamespaceAndPath(MOD_ID, "bench"),
                        new TestEnvironmentDefinition.AllOf());
        add(event, bench, "the_server_session_is_up_and_tools_are_registered", 200, BASE::theServerSessionIsUpAndToolsAreRegistered);
        add(event, bench, "resolves_tag_based_recipe_results", 100, RECIPE::resolvesTagBasedRecipeResults);
        add(event, bench, "block_facts_require_successful_removal", 100, GameFactTests::blockFactsRequireSuccessfulRemoval);
        add(event, bench, "damage_facts_report_health_loss", 100, GameFactTests::damageFactsReportHealthLoss);
        add(event, bench, "entity_use_preserves_returned_items", 100, BodyInteractionGameTests::entityUsePreservesReturnedItems);
        add(event, bench, "item_use_replaces_the_held_stack", 100, BodyInteractionGameTests::itemUseReplacesTheHeldStack);
        add(event, bench, "entity_actions_respect_dimensions", 100, BodyInteractionGameTests::entityActionsRespectDimensions);
        add(event, bench, "body_players_release_their_caches", 100, BodyInteractionGameTests::bodyPlayersReleaseTheirCaches);

        add(event, bench, "gaze_returns_the_first_pickable_entity", MOVEMENT, 200, QUERY::gazeReturnsTheFirstPickableEntity);
        add(event, bench, "gaze_picks_an_entity_containing_the_eye", MOVEMENT, 200, QUERY::gazePicksAnEntityContainingTheEye);
        add(event, bench, "gaze_lets_a_block_occlude_an_entity_behind_it", MOVEMENT, 200, QUERY::gazeLetsABlockOccludeAnEntityBehindIt);
        add(event, bench, "gaze_reports_a_miss_inside_loaded_space", MOVEMENT, 200, QUERY::gazeReportsAMissInsideLoadedSpace);
        add(event, bench, "scan_pages_are_nearest_first_and_read_the_captured_snapshot", 200, QUERY::scanPagesAreNearestFirstAndReadTheCapturedSnapshot);
        add(event, bench, "scan_includes_diagonal_blocks_inside_the_euclidean_radius", 200, QUERY::scanIncludesDiagonalBlocksInsideTheEuclideanRadius);
        add(event, bench, "block_scan_budget_bounds_positions_and_reports_partial_coverage", 200, QUERY::blockScanBudgetBoundsPositionsAndReportsPartialCoverage);
        add(event, bench, "partial_block_scan_spends_its_budget_near_the_body_first", 200, QUERY::partialBlockScanSpendsItsBudgetNearTheBodyFirst);
        add(event, bench, "entity_scan_budget_bounds_candidates_and_reports_partial_coverage", 200, QUERY::entityScanBudgetBoundsCandidatesAndReportsPartialCoverage);
        add(event, bench, "invalid_scan_filter_is_rejected", 200, QUERY::invalidScanFilterIsRejected);

        add(event, bench, "body_damage_and_control_changes_stay_with_their_subject", 100, EVENT::bodyDamageAndControlChangesStayWithTheirSubject);
        add(event, bench, "only_committed_deaths_release_bodies_and_drop_equipment", 150, EVENT::onlyCommittedDeathsReleaseBodiesAndDropEquipment);
        add(event, bench, "partial_pickup_and_borrowed_tool_break_report_committed_quantities", 100, EVENT::partialPickupAndBorrowedToolBreakReportCommittedQuantities);
        add(event, bench, "stopping_an_active_mine_keeps_the_block_and_its_receipt", 100, EVENT::stoppingAnActiveMineKeepsTheBlockAndItsReceipt);
        add(event, bench, "placing_and_breaking_report_only_committed_blocks", 100, EVENT::placingAndBreakingReportOnlyCommittedBlocks);

        add(event, bench, "release_fires_once_in_the_new_direction", 100, HELD::releaseFiresOnceInTheNewDirection);
        add(event, bench, "cancel_keeps_ammunition_and_stale_release_cannot_end_the_next_draw", 100, HELD::cancelKeepsAmmunitionAndStaleReleaseCannotEndTheNextDraw);
        add(event, bench, "changing_slots_interrupts_an_active_shield", 100, HELD::changingSlotsInterruptsAnActiveShield);
        add(event, bench, "only_changes_to_the_held_stack_interrupt_use", 100, HELD::onlyChangesToTheHeldStackInterruptUse);
        add(event, bench, "a_borrowed_hand_cannot_start_a_native_hold", 100, HELD::aBorrowedHandCannotStartANativeHold);
        add(event, bench, "the_tool_surface_observes_and_cancels_the_same_session", 100, HELD::theToolSurfaceObservesAndCancelsTheSameSession);
        add(event, bench, "abandoned_use_times_out_without_shooting", 450, HELD::abandonedUseTimesOutWithoutShooting);
        add(event, bench, "a_food_use_finishes_once_and_gives_the_hand_back", 100, HELD::aFoodUseFinishesOnceAndGivesTheHandBack);
        add(event, bench, "releasing_a_body_frees_its_operation_slot", 100, HELD::releasingABodyFreesItsOperationSlot);
        add(event, bench, "a_custom_body_declares_unsupported_before_use", 100, HELD::aCustomBodyDeclaresUnsupportedBeforeUse);

        add(event, bench, "every_carrier_type_is_registered_under_its_id", 100, CARRIER::everyCarrierTypeIsRegisteredUnderItsId);
        add(event, bench, "a_marker_is_a_body_without_a_carrier", 100, CARRIER::aMarkerIsABodyWithoutACarrier);
        add(event, bench, "only_the_declared_body_has_native_movement", 100, CARRIER::onlyTheDeclaredBodyHasNativeMovement);
        add(event, bench, "walker_keeps_its_carrier_during_player_interactions", 100, CARRIER::walkerKeepsItsCarrierDuringPlayerInteractions);
        add(event, bench, "late_carrier_keeps_its_vanilla_state", 100, CARRIER::lateCarrierKeepsItsVanillaState);
        add(event, bench, "player_body_joins_and_leaves_the_player_list", 100, CARRIER::playerBodyJoinsAndLeavesThePlayerList);
        add(event, bench, "human_spawn_requires_clearance", 100, CARRIER::verifyHumanSpawnClearance);
        add(event, bench, "cancelled_body_requests_keep_the_registry_intact", 100, CARRIER::cancelledBodyRequestsKeepTheRegistryIntact);
        add(event, bench, "cancelled_player_body_join_leaves_no_login", 100, CARRIER::cancelledPlayerBodyJoinLeavesNoLogin);
        add(event, bench, "a_human_acknowledges_dimension_changes", 100, CARRIER::aHumanAcknowledgesDimensionChanges);
        add(event, bench, "a_kicked_player_body_stays_offline_until_recalled", 100, CARRIER::aKickedPlayerBodyStaysOfflineUntilRecalled);
        add(event, bench, "player_body_disconnect_runs_on_server", 100, CARRIER::playerBodyDisconnectRunsOnServer);
        add(event, bench, "recalling_a_player_body_rejects_reentry_and_honors_release", 150,
                CARRIER::recallingAPlayerBodyRejectsReentryAndHonorsRelease);
        add(event, bench, "human_online_state_survives_reload", 100, BodyPersistenceGameTests::humanOnlineStateSurvivesReload);
        add(event, bench, "malformed_custom_items_block_snapshot_replacement", 100,
                BodyPersistenceGameTests::malformedCustomItemsBlockSnapshotReplacement);
        add(event, bench, "failed_recall_can_retry_from_saved_data", 100, BodyPersistenceGameTests::failedRecallCanRetryFromSavedData);
        add(event, bench, "failed_online_restore_keeps_body_recoverable", 100,
                BodyPersistenceGameTests::failedOnlineRestoreKeepsBodyRecoverable);
        add(event, bench, "a_dead_human_leaves_the_player_list", 100, CARRIER::aDeadHumanLeavesThePlayerList);
        add(event, bench, "a_human_body_walks_to_a_destination_through_the_route_port", MOVEMENT, 600, CARRIER::aHumanBodyWalksToADestinationThroughTheRoutePort);
        add(event, bench, "held_input_moves_a_player_body", MOVEMENT, 600, CARRIER::heldInputMovesAPlayerBody);
        add(event, bench, "held_input_expires_when_nobody_renews_it", 100, CARRIER::heldInputExpiresWhenNobodyRenewsIt);
        add(event, bench, "a_route_comes_back_as_straight_lines", MOVEMENT, 400, CARRIER::aRouteComesBackAsStraightLines);
        add(event, bench, "a_route_through_a_closed_door_says_to_open_it", MOVEMENT, 400, CARRIER::aRouteThroughAClosedDoorSaysToOpenIt);
        add(event, bench, "a_body_pushed_against_a_wall_stops_there", MOVEMENT, 400, CARRIER::aBodyPushedAgainstAWallStopsThere);
        add(event, bench, "a_long_route_is_bounded_work", LONG_ROUTE, 400, CARRIER::aLongRouteIsBoundedWork);
        add(event, bench, "a_body_toggles_a_lever_on_the_server_thread", 100, CARRIER::aBodyTogglesALeverOnTheServerThread);
        add(event, bench, "a_body_fills_a_hole_with_the_block_it_carries", MOVEMENT, 400, CARRIER::aBodyFillsAHoleWithTheBlockItCarries);
        add(event, bench, "a_block_is_not_placed_where_a_creature_stands", MOVEMENT, 200, CARRIER::aBlockIsNotPlacedWhereACreatureStands);
        add(event, bench, "a_body_against_a_wall_reports_itself_blocked", MOVEMENT, 400, CARRIER::aBodyAgainstAWallReportsItselfBlocked);
        add(event, bench, "held_input_moves_and_lifts_the_body", MOVEMENT, 400, CARRIER::heldInputMovesAndLiftsTheBody);
        add(event, bench, "a_declared_body_walks_up_a_one_block_step", MOVEMENT, 400, CARRIER::aDeclaredBodyWalksUpAOneBlockStep);
        add(event, bench, "a_steered_body_plans_and_walks_a_given_route", MOVEMENT, 400, CARRIER::aSteeredBodyPlansAndWalksAGivenRoute);
        add(event, bench, "replacing_a_human_walk_preserves_the_new_route", MOVEMENT, 80, CARRIER::replacingAHumanWalkPreservesTheNewRoute);
        add(event, bench, "a_steered_body_plans_a_route_over_ground_it_can_stand_on", MOVEMENT, 200, CARRIER::aSteeredBodyPlansARouteOverGroundItCanStandOn);

        add(event, bench, "status_follows_the_providers_live_entity", 200, EXTERNAL::statusFollowsTheProvidersLiveEntity);
        add(event, bench, "placing_a_block_puts_it_in_the_world", 200, PLAYER::placingABlockPutsItInTheWorld);
        add(event, bench, "transferring_from_a_container_moves_the_stack", 200, PLAYER::transferringFromAContainerMovesTheStack);
        add(event, bench, "a_partial_container_transfer_preserves_the_remainder", 200, PLAYER::partialContainerTransferPreservesTheRemainder);
        add(event, bench, "a_partial_transfer_to_a_container_preserves_the_remainder", 200, PLAYER::partialTransferToAContainerPreservesTheRemainder);
        add(event, bench, "partial_transfers_preserve_both_slots", 100, ItemStoreTransferGameTests::partialTransfersPreserveBothSlots);
        add(event, bench, "failed_container_writes_restore_both_slots", 100, ItemStoreTransferGameTests::failedContainerWritesRestoreBothSlots);
        add(event, bench, "vanilla_containers_control_extraction", 100, ItemStoreTransferGameTests::vanillaContainersControlExtraction);
        add(event, bench, "machine_transfers_commit_only_matching_amounts", 100, ItemStoreTransferGameTests::machineTransfersCommitOnlyMatchingAmounts);
        add(event, bench, "time_follows_the_dimension_clock", 100, PLAYER::timeFollowsTheDimensionClock);
        add(event, bench, "crafting_at_a_table_consumes_the_ingredients", 200, PLAYER::craftingAtATableConsumesTheIngredients);
        add(event, bench, "crafting_without_a_table_respects_the_player_grid", 200, PLAYER::craftingWithoutATableRespectsThePlayerGrid);
        add(event, bench, "a_furnace_burns_fuel_into_output", 600, PLAYER::aFurnaceBurnsFuelIntoOutput);
        add(event, bench, "specialized_furnaces_accept_only_their_own_recipes", 100, PLAYER::specializedFurnacesAcceptOnlyTheirOwnRecipes);
        add(event, bench, "interacting_with_a_block_toggles_it", 200, PLAYER::interactingWithABlockTogglesIt);
        add(event, bench, "walker_reaches_both_ends_of_a_flat_path", 200, PLAYER::walkerReachesBothEndsOfAFlatPath);
        add(event, bench, "a_body_uses_the_item_in_its_hand", 300, PLAYER::aBodyUsesTheItemInItsHand);
        add(event, bench, "inspecting_a_block_reads_what_it_holds_without_opening_it", 200, PLAYER::inspectingABlockReadsWhatItHoldsWithoutOpeningIt);
        add(event, bench, "reading_an_actors_own_state_reports_live_health", 200, PLAYER::readingAnActorsOwnStateReportsLiveHealth);
        add(event, bench, "reading_the_world_around_an_actor_reports_its_position_and_time", 200, PLAYER::readingTheWorldAroundAnActorReportsItsPositionAndTime);
        add(event, bench, "locating_reports_what_it_searched_and_what_it_found", 300, PLAYER::locatingReportsWhatItSearchedAndWhatItFound);
        add(event, bench, "locate_saved_chunks", 200, GeneratedChunkSearchGameTests::savedChunks);
        add(event, bench, "listing_what_the_body_could_craft_matches_its_inventory", 200, PLAYER::listingWhatTheBodyCouldCraftMatchesItsInventory);
        add(event, bench, "reading_an_entity_and_a_stack_reports_what_decisions_need", 200, PLAYER::readingAnEntityAndAStackReportsWhatDecisionsNeed);
        add(event, bench, "a_command_runs_only_after_an_operator_approves_that_exact_line", 200, PLAYER::aCommandRunsOnlyAfterAnOperatorApprovesThatExactLine);
        add(event, bench, "world_queries_respect_the_build_ceiling", 100, PLAYER::worldQueriesRespectTheBuildCeiling);
        add(event, bench, "approved_commands_report_the_dispatch_result", 100, PLAYER::approvedCommandsReportTheDispatchResult);
        add(event, bench, "tool_requests_respect_combined_permissions", 100, BASE::toolRequestsRespectCombinedPermissions);
    }

    private static void add(RegisterGameTestsEvent event, Holder<TestEnvironmentDefinition<?>> environment,
                            String name, int maxTicks, Consumer<GameTestHelper> body) {
        add(event, environment, name, PLAZA, maxTicks, body);
    }

    private static void add(RegisterGameTestsEvent event, Holder<TestEnvironmentDefinition<?>> environment,
                            String name, Identifier structure, int maxTicks, Consumer<GameTestHelper> body) {
        TestData<Holder<TestEnvironmentDefinition<?>>> data =
                new TestData<>(environment, structure, maxTicks, 0, true, Rotation.NONE);
        event.registerTest(Identifier.fromNamespaceAndPath(MOD_ID, name), new Body(data, body));
    }

    /** An instance whose body is a method reference, so no test-function registry entry is involved. */
    private static final class Body extends GameTestInstance {
        private final Consumer<GameTestHelper> body;

        Body(TestData<Holder<TestEnvironmentDefinition<?>>> data, Consumer<GameTestHelper> body) {
            super(data);
            this.body = body;
        }

        @Override
        public void run(GameTestHelper helper) {
            body.accept(helper);
        }

        /**
         * The shape a function-shaped test would serialise to. Nothing serialises this one — it is registered
         * in code — but the base class asks, and answering with the closest honest shape keeps the compiler
         * and any future data export from inventing a new type.
         */
        @Override
        public MapCodec<? extends GameTestInstance> codec() {
            return FunctionGameTestInstance.CODEC;
        }

        @Override
        protected net.minecraft.network.chat.MutableComponent typeDescription() {
            return net.minecraft.network.chat.Component.translatable("test.type.tianshu_ferry.bench");
        }
    }

    private TianshuTestFunctions() {
    }
}
