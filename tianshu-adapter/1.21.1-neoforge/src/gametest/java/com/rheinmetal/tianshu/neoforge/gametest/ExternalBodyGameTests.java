package com.rheinmetal.tianshu.neoforge.gametest;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.EntityActions;
import com.rheinmetal.tianshu.api.entity.EntityActor;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.rheinmetal.tianshu.api.entity.EntityProvider;
import com.rheinmetal.tianshu.api.game.ActorStatusPort;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.client.tool.BodyStatusTool;
import com.rheinmetal.tianshu.mc.tool.ActorStatusSource;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Wolf;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** A content mod can expose just the state of its own living entity. */
@GameTestHolder(TianshuGameTests.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ExternalBodyGameTests {
    @GameTest(template = "plaza")
    public void statusFollowsTheProvidersLiveEntity(GameTestHelper helper) {
        Wolf wolf = helper.spawn(EntityType.WOLF, 1, 2, 1);
        var owner = UUID.randomUUID();
        wolf.setOwnerUUID(owner);
        var body = new WolfBody(wolf);
        var args = new JsonObject();
        args.addProperty("body", body.id());
        Runnable unregister = EntityActors.register(new EntityProvider() {
            @Override
            public Optional<EntityActor> resolve(String id) {
                return body.id().equals(id) && wolf.isAlive() ? Optional.of(body) : Optional.empty();
            }

            @Override
            public Optional<EntityActions> actions(String id) {
                return resolve(id).map(ignored -> body);
            }
        });
        try {
            wolf.setHealth(3);
            var caller = ToolCaller.player(owner.toString(), false);
            var reply = TianshuTools.callJson(BodyStatusTool.ID, args, caller, ToolSide.SERVER).getNow(null);
            if (reply == null || !reply.get("ok").getAsBoolean()
                    || reply.getAsJsonObject("result").get("health").getAsFloat() != wolf.getHealth()) {
                helper.fail("expected the external wolf's live health, got " + reply);
            }
        } finally {
            unregister.run();
        }
        if (!wolf.isAlive() || EntityActors.resolve(body.id()).isPresent()) {
            helper.fail("withdrawing the provider must leave the wolf in its own world");
        }
        helper.succeed();
    }

    private record WolfBody(Wolf wolf) implements EntityActor, EntityActions {
        @Override public String id() { return wolf.getStringUUID(); }
        @Override public String ownerModule() { return TianshuGameTests.MOD_ID; }
        @Override public UUID ownerPlayer() { return wolf.getOwnerUUID(); }
        @Override public boolean operator() { return false; }
        @Override public Set<EntityCapability> capabilities() { return Set.of(); }

        @Override
        public ActorPosition position() {
            return new ActorPosition(wolf.level().dimension().location().toString(), wolf.getX(), wolf.getY(), wolf.getZ());
        }

        @Override
        public Optional<ActorStatusPort> status() {
            return Optional.of(actor -> CompletableFuture.completedFuture(ActorStatusSource.snapshot(actor, wolf)));
        }
    }
}
