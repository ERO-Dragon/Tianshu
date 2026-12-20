package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.assembly.SignalFailures;
import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.entity.ActionWaits;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntityItemHoldPort;
import com.rheinmetal.tianshu.api.entity.ItemHoldState;
import com.rheinmetal.tianshu.api.entity.ItemHoldState.Phase;
import com.rheinmetal.tianshu.api.game.ActionReport;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.client.tool.BodyOperations;
import com.rheinmetal.tianshu.mc.tool.ActionReports;
import com.rheinmetal.tianshu.mc.tool.ToolActors;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Server-thread ownership of native player use. Vanilla advances the actual hand once in doTick. */
final class HumanItemHolds implements EntityItemHoldPort {
    private final BodyRegistry bodies;
    private final Map<UUID, Session> active = new HashMap<>();
    private final Map<UUID, ItemHoldState> last = new HashMap<>();

    HumanItemHolds(BodyRegistry bodies) {
        this.bodies = bodies;
    }

    @Override
    public CompletableFuture<ItemHoldState> current(ActorRef actor) {
        return bodies.supplyOnServer(() -> {
            var body = resolve(actor);
            if (body.kind() != BodyKind.HUMAN) {
                return ItemHoldState.UNSUPPORTED;
            }
            Session session = currentSession(body.id());
            return session == null ? last.getOrDefault(body.id(), ItemHoldState.IDLE) : session.snapshot();
        });
    }

    @Override
    public CompletableFuture<ItemHoldState> start(ActorRef actor) {
        return bodies.supplyOnServer(() -> startNow(actor, human(actor)));
    }

    private ItemHoldState startNow(ActorRef actor, BodyRegistry.BodyState body) {
        UUID id = body.id();
        if (!(body.entity() instanceof ServerPlayer player) || !PlayerBodies.isBody(player) || !player.isAlive()) {
            throw new ToolException(ToolError.UNAVAILABLE, "the human body is offline");
        }
        requireFreeHand(id);
        if (player.isUsingItem() || bodies.hasBorrowedPlayer(id)) {
            throw new ToolException(ToolError.BUSY, "another action is using the body's hand");
        }
        int slot = bodies.activeSlot(id.toString());
        Inventory inventory = player.getInventory();
        if (!Inventory.isHotbarSlot(slot)) {
            throw new ToolException(ToolError.INVALID_ARGS, "equip a hotbar slot before starting a held use");
        }
        ItemStack stack = inventory.getItem(slot);
        // The use duration takes no entity before 1.20.5: it is a property of the stack alone.
        if (stack.isEmpty() || stack.getUseDuration() <= 0
                || stack.getItem() instanceof CrossbowItem && CrossbowItem.isCharged(stack)) {
            throw new ToolException(ToolError.INVALID_ARGS, "the active item cannot start a held use");
        }
        Runnable unlock = BodyOperations.reserveItemHold(id.toString());
        int previousSlot = inventory.selected;
        try {
            inventory.selected = slot;
            var before = ActionReports.capture(actor, ToolActors.forPlayer(player));
            var result = player.gameMode.useItem(player, player.serverLevel(), stack, InteractionHand.MAIN_HAND);
            if (!player.isUsingItem() || player.getUsedItemHand() != InteractionHand.MAIN_HAND) {
                throw new ToolException(ToolError.FAILED, "the item did not start a held use: " + result);
            }
            Session session = new Session(actor, player, slot, before, unlock);
            active.put(id, session);
            last.remove(id);
            return session.snapshot();
        } catch (RuntimeException | Error failure) {
            try {
                player.stopUsingItem();
            } finally {
                inventory.selected = previousSlot;
                unlock.run();
            }
            throw failure;
        }
    }

    void requireFreeHand(UUID id) {
        if (currentSession(id) != null) {
            throw new ToolException(ToolError.BUSY, "the body is already using an item");
        }
    }

    private Session currentSession(UUID id) {
        Session session = active.get(id);
        return session != null && validate(session) ? session : null;
    }

    @Override
    public CompletableFuture<ItemHoldState> end(ActorRef actor, String sessionId, boolean release) {
        return bodies.supplyOnServer(() -> {
            UUID id = human(actor).id();
            Session session = active.get(id);
            if (session == null) {
                var receipt = last.get(id);
                if (receipt != null && receipt.sessionId().equals(sessionId)) {
                    return receipt;
                }
            }
            if (session == null || !session.token.equals(sessionId)) {
                throw new ToolException(ToolError.INVALID_ARGS, "the sessionId does not match this body's held use");
            }
            if (!validate(session)) {
                return last.get(id);
            }
            return release ? finish(session, Phase.RELEASED, ActionOutcome.DONE, "released the held item")
                    : finish(session, Phase.CANCELLED, ActionOutcome.STOPPED, "cancelled the held use");
        });
    }

    private BodyRegistry.BodyState resolve(ActorRef actor) {
        EntityActors.checkAccess(actor.caller(), actor.id()).ifPresent(error -> { throw error; });
        return bodies.state(actor.id()).orElseThrow(() ->
                new ToolException(ToolError.UNAVAILABLE, "the body is no longer present"));
    }

    private BodyRegistry.BodyState human(ActorRef actor) {
        var body = resolve(actor);
        if (body.kind() != BodyKind.HUMAN) {
            throw new ToolException(ToolError.UNSUPPORTED_ACTOR, "this carrier cannot sustain item use across calls");
        }
        return body;
    }

    void beforeTick(ServerPlayer player) {
        Session session = active.get(player.getUUID());
        if (session != null && validate(session)) {
            session.elapsed++;
        }
    }

    void afterTick(ServerPlayer player) {
        Session session = active.get(player.getUUID());
        if (session == null) {
            return;
        }
        if (!player.isUsingItem() && session.elapsed >= session.duration) {
            finish(session, Phase.FINISHED, ActionOutcome.DONE, "the item finished its use");
        } else {
            validate(session);
        }
    }

    private boolean validate(Session session) {
        var player = session.player;
        if (!player.isAlive() || player.level() != session.level || session.stack.isEmpty() || !session.ownsHand()
                || player.getInventory().selected != session.slot || player.getMainHandItem() != session.stack) {
            interrupt(player.getUUID(), "the body, hand or item changed");
            return false;
        }
        if (session.elapsed >= ActionWaits.ITEM_USE.actionTicks()
                || System.nanoTime() - session.started >= TimeUnit.MILLISECONDS.toNanos(ActionWaits.ITEM_USE.actionMillis())) {
            finish(session, Phase.TIMED_OUT, ActionOutcome.TIMED_OUT, "the item hold timed out");
            return false;
        }
        return true;
    }

    void interrupt(UUID id, String reason) {
        Session session = active.get(id);
        if (session != null) {
            finish(session, Phase.INTERRUPTED, ActionOutcome.STOPPED, reason);
        }
    }

    private ItemHoldState finish(Session session, Phase phase, ActionOutcome outcome, String detail) {
        ServerPlayer player = session.player;
        UUID id = player.getUUID();
        active.remove(id);
        ActionReport report;
        try {
            try {
                if (phase == Phase.RELEASED) {
                    player.releaseUsingItem();
                }
            } finally {
                if (session.ownsHand()) {
                    player.stopUsingItem();
                }
            }
            report = ActionReports.after(session.actor, ToolActors.forPlayer(player), session.before, outcome, detail);
        } catch (RuntimeException failure) {
            SignalFailures.report("action", "entity.item.hold", failure);
            phase = Phase.INTERRUPTED;
            report = ActionReport.of(ActionReports.subjectOf(session.actor), ActionOutcome.FAILED,
                    "held use could not be settled");
        } finally {
            session.unlock.run();
        }
        ItemHoldState result = session.state(phase, report);
        last.put(id, result);
        return result;
    }

    void forget(UUID id) {
        interrupt(id, "the body was released");
        last.remove(id);
    }

    void close() {
        for (UUID id : List.copyOf(active.keySet())) {
            interrupt(id, "the server stopped");
        }
        last.clear();
    }

    private static final class Session {
        private final String token = UUID.randomUUID().toString();
        private final long started = System.nanoTime();
        private final ActorRef actor;
        private final ServerPlayer player;
        private final ServerLevel level;
        private final int slot;
        private final ItemStack stack;
        private final String itemId;
        private final int duration;
        private final ActionReports.Capture before;
        private final Runnable unlock;
        private int elapsed;

        Session(ActorRef actor, ServerPlayer player, int slot, ActionReports.Capture before, Runnable unlock) {
            this.actor = actor;
            this.player = player;
            this.level = player.serverLevel();
            this.slot = slot;
            this.stack = player.getUseItem();
            this.itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            this.duration = player.getUseItemRemainingTicks();
            this.before = before;
            this.unlock = unlock;
        }

        boolean ownsHand() {
            return player.isUsingItem() && player.getUseItem() == stack;
        }

        ItemHoldState snapshot() {
            return state(Phase.HOLDING, null);
        }

        ItemHoldState state(Phase phase, ActionReport report) {
            return new ItemHoldState(phase, token, itemId, elapsed, Math.min(duration, ActionWaits.ITEM_USE.actionTicks()),
                    report);
        }
    }
}
