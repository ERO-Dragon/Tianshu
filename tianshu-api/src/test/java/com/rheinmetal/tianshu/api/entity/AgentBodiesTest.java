package com.rheinmetal.tianshu.api.entity;

import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AgentBodiesTest {

    @AfterEach
    void clean() {
        EntityActors.clearForTests();
    }

    @Test
    void aProviderIsResolvableUntilItsRegistrationIsDropped() {
        EntityActor body = body("body-1", Set.of());
        Runnable unregister = EntityActors.register(id -> "body-1".equals(id) ? Optional.of(body) : Optional.empty());

        assertEquals(Optional.of(body), EntityActors.resolve("body-1"));
        assertTrue(EntityActors.resolve("body-2").isEmpty());

        unregister.run();
        assertTrue(EntityActors.resolve("body-1").isEmpty());
    }

    @Test
    void aServerEntryPointBindsTheRequestToItsOwnModuleAndCreatingPlayer() {
        UUID player = UUID.randomUUID();
        var request = ToolCaller.mod("maid").actingFor(player.toString());
        var controller = BodyController.forRequest("maid", request);
        assertEquals(player, controller.playerId());
        assertTrue(controller.refusal("maid", player).isEmpty());
        assertEquals(BodyFailure.PLAYER_DENIED.id(), controller.refusal("maid", null).orElseThrow().wireMessage());
        assertEquals(BodyFailure.CONTROLLER_MISMATCH,
                assertThrows(BodyToolException.class, () -> BodyController.forRequest("other", request)).reason());
        assertTrue(BodyController.forRequest("maid", ToolCaller.mod("maid")).refusal("maid", null).isEmpty());
    }

    @Test
    void anExternalBodyWithoutAPlayerOwnerDoesNotGrantDirectPlayerAccessByDefault() {
        EntityActors.register(id -> Optional.of(body(id, Set.of())));
        var caller = ToolCaller.player(UUID.randomUUID().toString(), true);
        assertEquals(BodyFailure.PLAYER_DENIED.id(), EntityActors.checkAccess(caller, "body-1").orElseThrow().wireMessage());
    }

    @Test
    void aPlayerIsNeverCheckedForBodyCapabilities() {
        assertTrue(EntityActors.checkCapability(ActorRef.player("p", true), EntityCapability.MINE).isEmpty());
    }

    @Test
    void directActionsRecheckTheControllerForEveryCall() {
        var module = ToolCaller.mod("maid");
        var self = ToolCaller.body("body-1", module);
        var actions = EntityActors.actions(ActorRef.of(self));
        var owner = new java.util.concurrent.atomic.AtomicReference<>("maid");
        var seen = new java.util.ArrayList<String>();
        EntityActors.register(new EntityProvider() {
            public Optional<EntityActor> resolve(String id) {
                return Optional.of(body(id, Set.of(EntityCapability.MOVE), owner.get()));
            }

            public Optional<EntityActions> actions(String id) {
                return Optional.of(new EntityActions() {
                    public Optional<EntityInputPort> input() {
                        return Optional.of(new EntityInputPort() {
                            public void drive(ActorRef actor, BodyInput keys) { seen.add(actor.id()); }
                            public void release(ActorRef actor) { seen.add(actor.id()); }
                            public Optional<BodyInput> current(ActorRef actor) { return Optional.empty(); }
                        });
                    }
                });
            }
        });
        actions.drive(BodyInput.NEUTRAL);
        var wrongBody = EntityActors.actions(ActorRef.body("body-2", self));
        assertEquals(BodyFailure.SELF_ONLY, assertThrows(BodyToolException.class, wrongBody::releaseInput).reason());
        var proxy = module.actingFor(UUID.randomUUID().toString());
        assertEquals(BodyFailure.PLAYER_DENIED, assertThrows(BodyToolException.class,
                () -> EntityActors.actions(ActorRef.body("body-1", proxy)).heldInput()).reason());
        owner.set("other");
        assertEquals(BodyFailure.CONTROLLER_MISMATCH,
                assertThrows(BodyToolException.class, actions::releaseInput).reason());
        assertEquals(java.util.List.of("body-1"), seen);
    }

    @Test
    void synchronousProviderErrorsReachTheReturnedFuture() {
        var failure = new IllegalStateException("provider unavailable");
        EntityActors.register(id -> { throw failure; });
        var result = EntityActors.actions(ActorRef.body("body-1", ToolCaller.mod("maid"))).status();
        assertEquals(failure, assertThrows(java.util.concurrent.CompletionException.class, result::join).getCause());
    }

    @Test
    void aProviderWithoutHandlersReportsUnavailable() {
        EntityActors.register(id -> Optional.of(body(id, Set.of(), "maid")));
        var actions = EntityActors.actions(ActorRef.body("body-1", ToolCaller.mod("maid")));
        var error = assertThrows(java.util.concurrent.CompletionException.class, () -> actions.status().join());
        assertEquals(ToolError.UNAVAILABLE, ((ToolException) error.getCause()).code());
    }

    @Test
    void anOptionalHoldPortIsDistinctFromAccessDenialAndAnUnavailableProvider() {
        var capabilities = Set.of(EntityCapability.USE, EntityCapability.INVENTORY);
        var unregister = EntityActors.register(new EntityProvider() {
            @Override
            public Optional<EntityActor> resolve(String id) {
                return Optional.of(body(id, capabilities, "maid"));
            }

            @Override
            public Optional<EntityActions> actions(String id) {
                return Optional.of(new EntityActions() {});
            }
        });
        var actions = EntityActors.actions(ActorRef.body("body-1", ToolCaller.mod("maid")));
        assertEquals(ItemHoldState.UNSUPPORTED, actions.itemHold().join());
        assertFailure(ToolError.UNSUPPORTED_ACTOR, actions.startItemHold());
        assertFailure(ToolError.UNSUPPORTED_ACTOR, actions.endItemHold("draw", true));

        var stranger = EntityActors.actions(ActorRef.body("body-1", ToolCaller.mod("other")));
        assertFailure(ToolError.NO_PERMISSION, stranger.itemHold());
        assertFailure(ToolError.NO_PERMISSION, stranger.startItemHold());
        assertFailure(ToolError.NO_PERMISSION, stranger.endItemHold("draw", false));

        unregister.run();
        assertFailure(ToolError.UNAVAILABLE, actions.itemHold());
        assertFailure(ToolError.UNAVAILABLE, actions.startItemHold());
        assertFailure(ToolError.UNAVAILABLE, actions.endItemHold("draw", true));
    }

    private static void assertFailure(ToolError expected, CompletableFuture<?> result) {
        var error = assertThrows(CompletionException.class, result::join);
        assertEquals(expected, ((ToolException) error.getCause()).code());
    }

    @Test
    void accessIsJudgedByTheOwningProviderForPlayerCalls() {
        EntityProvider provider = new EntityProvider() {
            @Override
            public Optional<EntityActor> resolve(String bodyId) {
                return "body-1".equals(bodyId) ? Optional.of(body("body-1", Set.of())) : Optional.empty();
            }

            @Override
            public Optional<com.rheinmetal.tianshu.api.tool.ToolException> checkAccess(
                    com.rheinmetal.tianshu.api.tool.ToolCaller caller, String bodyId) {
                return Optional.of(new com.rheinmetal.tianshu.api.tool.ToolException(
                        com.rheinmetal.tianshu.api.tool.ToolError.NO_PERMISSION, "denied"));
            }
        };
        EntityActors.register(provider);

        assertTrue(EntityActors.checkAccess(
                com.rheinmetal.tianshu.api.tool.ToolCaller.player("p", true), "body-1").isPresent());
        assertTrue(EntityActors.checkAccess(
                com.rheinmetal.tianshu.api.tool.ToolCaller.agent(true), "body-1").isPresent());
    }

    @Test
    void aBodyThatDeclaresTheCapabilityPasses() {
        EntityActors.register(id -> "body-1".equals(id)
                ? Optional.of(body("body-1", Set.of(EntityCapability.MOVE, EntityCapability.MINE)))
                : Optional.empty());

        assertTrue(EntityActors.checkCapability(ActorRef.body("body-1", ToolCaller.agent(true)), EntityCapability.MINE).isEmpty());
    }

    @Test
    void aBodyWithoutTheCapabilityIsRefusedAsUnsupported() {
        EntityActors.register(id -> "float".equals(id)
                ? Optional.of(body("float", Set.of(EntityCapability.MOVE, EntityCapability.LOOK)))
                : Optional.empty());

        ToolException refusal = EntityActors.checkCapability(ActorRef.body("float", ToolCaller.agent(true)), EntityCapability.MINE)
                .orElseThrow();

        assertEquals(ToolError.UNSUPPORTED_ACTOR, refusal.code());
        assertTrue(refusal.getMessage().contains("float"));
    }

    @Test
    void aMissingBodyIsUnavailableRatherThanUnsupported() {
        ToolException refusal = EntityActors.checkCapability(ActorRef.body("gone", ToolCaller.agent(true)), EntityCapability.MOVE)
                .orElseThrow();

        assertEquals(ToolError.UNAVAILABLE, refusal.code());
    }

    /**
     * The listing and the detail are one capability, not two.
     *
     * <p>A carrier that could be listed but not read would answer "an iron pickaxe in slot 0" and then refuse to say
     * how much life was left in it. The gate is the declared capability, so removing {@code INVENTORY} has to close
     * both doors at once — and declaring it has to open both.</p>
     */
    @Test
    void theListingAndTheDetailAreGatedByTheSameCapability() {
        EntityActors.register(new EntityProvider() {
            @Override
            public Optional<EntityActor> resolve(String id) {
                return "bag".equals(id) ? Optional.of(body("bag", Set.of(), "maid")) : Optional.empty();
            }

            @Override
            public Optional<EntityActions> actions(String id) {
                return "bag".equals(id) ? Optional.of(new EntityActions() {
                    @Override
                    public Optional<EntityQueryPort> query() {
                        return Optional.of(new EntityQueryPort() {
                            @Override
                            public java.util.concurrent.CompletableFuture<ScanResult> scan(ActorRef actor,
                                                                                          ScanRequest request) {
                                throw new AssertionError("this test only reads the inventory");
                            }

                            @Override
                            public java.util.concurrent.CompletableFuture<com.rheinmetal.tianshu.api.game.InventorySnapshot>
                            inventory(ActorRef actor) {
                                throw new AssertionError("the capability check has to run before the port");
                            }
                        });
                    }

                    @Override
                    public Optional<com.rheinmetal.tianshu.api.game.ItemInspectPort> itemInspect() {
                        return Optional.of((actor, request) -> {
                            throw new AssertionError("the capability check has to run before the port");
                        });
                    }
                }) : Optional.empty();
            }
        });
        var actions = EntityActors.actions(ActorRef.body("bag", ToolCaller.mod("maid")));

        var listing = assertThrows(java.util.concurrent.CompletionException.class, () -> actions.inventory().join());
        var detail = assertThrows(java.util.concurrent.CompletionException.class,
                () -> actions.inspect(new com.rheinmetal.tianshu.api.game.ItemInspectRequest(
                        com.rheinmetal.tianshu.api.game.ItemSlot.of(0))).join());

        assertEquals(ToolError.UNSUPPORTED_ACTOR, ((ToolException) listing.getCause()).code());
        assertEquals(ToolError.UNSUPPORTED_ACTOR, ((ToolException) detail.getCause()).code());
    }

    private static EntityActor body(String id, Set<EntityCapability> capabilities) {
        return body(id, capabilities, "");
    }

    private static EntityActor body(String id, Set<EntityCapability> capabilities, String owner) {
        return new EntityActor() {
            @Override
            public String ownerModule() {
                return owner;
            }

            @Override
            public String id() {
                return id;
            }

            @Override
            public boolean operator() {
                return true;
            }

            @Override
            public ActorPosition position() {
                return new ActorPosition("minecraft:overworld", 0, 64, 0);
            }

            @Override
            public Set<EntityCapability> capabilities() {
                return capabilities;
            }
        };
    }
}
