package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.entity.EntityActionPort;
import com.rheinmetal.tianshu.api.entity.EntityActions;
import com.rheinmetal.tianshu.api.entity.EntityUsePort;
import com.rheinmetal.tianshu.api.entity.EntityAppearancePort;
import com.rheinmetal.tianshu.api.entity.EntityInputPort;
import com.rheinmetal.tianshu.api.entity.EntityItemPort;
import com.rheinmetal.tianshu.api.entity.EntityItemUsePort;
import com.rheinmetal.tianshu.api.entity.EntityItemHoldPort;
import com.rheinmetal.tianshu.api.entity.EntityMotionPort;
import com.rheinmetal.tianshu.api.entity.EntityQueryPort;
import com.rheinmetal.tianshu.api.entity.EntityReachPort;
import com.rheinmetal.tianshu.api.game.ActorStatus;
import com.rheinmetal.tianshu.api.game.ActorStatusPort;
import com.rheinmetal.tianshu.api.game.BlockInteractPort;
import com.rheinmetal.tianshu.api.game.BlockMachinePort;
import com.rheinmetal.tianshu.api.game.BlockPlacePort;
import com.rheinmetal.tianshu.api.game.ContainerTransferPort;
import com.rheinmetal.tianshu.api.game.CraftPort;
import com.rheinmetal.tianshu.api.game.ItemInspectPort;
import com.rheinmetal.tianshu.mc.tool.ActorStatusSource;
import com.rheinmetal.tianshu.mc.tool.AgentItemSource;
import com.rheinmetal.tianshu.mc.tool.AgentItemUseSource;
import com.rheinmetal.tianshu.mc.tool.BlockInteractSource;
import com.rheinmetal.tianshu.mc.tool.BlockMachineSource;
import com.rheinmetal.tianshu.mc.tool.BlockPlaceSource;
import com.rheinmetal.tianshu.mc.tool.BodyQuerySource;
import com.rheinmetal.tianshu.mc.tool.EntityReachSource;
import com.rheinmetal.tianshu.mc.tool.ContainerTransferSource;
import com.rheinmetal.tianshu.mc.tool.CraftSource;
import com.rheinmetal.tianshu.mc.tool.ItemInspectSource;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.LivingEntity;

import java.util.Optional;

/**
 * The handlers the built-in carriers offer. This is the same contract a third-party mod implements, which is what
 * keeps the built-in carriers from getting a private path through the platform.
 *
 * <p>Each handler is created once per server registry and reused; handlers themselves are stateless beyond the
 * registry they read. A third-party carrier may return only the handlers it can perform.</p>
 */
public final class CarrierActions implements EntityActions {

    private final ActorStatusPort status;
    private final EntityMotionPort motion;
    private final EntityInputPort input;
    private final EntityAppearancePort appearance;
    private final EntityActionPort action;
    private final EntityItemPort items;
    private final EntityQueryPort query;
    private final EntityReachPort reach;
    private final BlockPlacePort placement;
    private final BlockInteractPort interaction;
    private final CraftPort craft;
    private final ContainerTransferPort transfer;
    private final BlockMachinePort machine;
    private final EntityItemUsePort itemUse;
    private final EntityItemHoldPort itemHold;
    private final EntityUsePort entityUse;
    private final ItemInspectPort itemInspect;

    public CarrierActions(MinecraftServer server, BodyRegistry bodies,
                          com.rheinmetal.tianshu.mc.tool.BlockStorageProbe probe) {
        this.status = actor -> bodies.supplyOnServer(() -> bodies.state(actor.id())
                .map(BodyRegistry.BodyState::entity)
                .filter(LivingEntity.class::isInstance)
                .map(entity -> ActorStatusSource.snapshot(actor, (LivingEntity) entity))
                .orElseGet(() -> ActorStatus.failure("that agent body is no longer in the world")));
        this.motion = new AgentMotionSource(server, bodies);
        this.input = new PlayerInputSource(bodies);
        this.appearance = new BodyAppearanceSource(bodies);
        this.action = new AgentActionSource(server, bodies);
        this.items = new AgentItemSource(server, bodies);
        this.query = new BodyQuerySource(server, bodies);
        this.reach = new EntityReachSource(server, bodies);
        this.placement = new BlockPlaceSource(server, bodies);
        this.interaction = new BlockInteractSource(server, bodies);
        this.craft = new CraftSource(server);
        this.transfer = new ContainerTransferSource(server, probe);
        this.machine = new BlockMachineSource(server);
        this.itemUse = new AgentItemUseSource(server, bodies);
        this.itemHold = bodies.itemHolds();
        this.entityUse = new AgentEntityUseSource(bodies);
        // One item read for every carrier kind: the platform's own reader is what a created body answers with, and a
        // module that keeps its items elsewhere answers with its own port instead.
        this.itemInspect = new ItemInspectSource(server);
    }

    @Override
    public Optional<ActorStatusPort> status() {
        return Optional.of(status);
    }

    @Override
    public Optional<EntityMotionPort> motion() {
        return Optional.of(motion);
    }

    @Override
    public Optional<EntityInputPort> input() {
        return Optional.of(input);
    }

    @Override
    public Optional<EntityActionPort> action() {
        return Optional.of(action);
    }

    @Override
    public Optional<EntityItemPort> items() {
        return Optional.of(items);
    }

    @Override
    public Optional<EntityQueryPort> query() {
        return Optional.of(query);
    }

    @Override
    public Optional<EntityReachPort> reach() {
        return Optional.of(reach);
    }

    @Override
    public Optional<ItemInspectPort> itemInspect() {
        return Optional.of(itemInspect);
    }

    @Override
    public Optional<BlockPlacePort> placement() {
        return Optional.of(placement);
    }

    @Override
    public Optional<BlockInteractPort> interaction() {
        return Optional.of(interaction);
    }

    @Override
    public Optional<CraftPort> craft() {
        return Optional.of(craft);
    }

    @Override
    public Optional<ContainerTransferPort> transfer() {
        return Optional.of(transfer);
    }

    @Override
    public Optional<BlockMachinePort> machine() {
        return Optional.of(machine);
    }

    @Override
    public Optional<EntityItemUsePort> itemUse() {
        return Optional.of(itemUse);
    }

    @Override
    public Optional<EntityItemHoldPort> itemHold() {
        return Optional.of(itemHold);
    }

    @Override
    public Optional<EntityUsePort> entityUse() {
        return Optional.of(entityUse);
    }

    @Override
    public Optional<EntityAppearancePort> appearance() {
        return Optional.of(appearance);
    }
}
