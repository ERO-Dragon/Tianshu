package com.rheinmetal.tianshu.neoforge.gametest;

import static com.rheinmetal.tianshu.neoforge.gametest.BenchCoordinates.at;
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
import java.util.concurrent.atomic.AtomicReference;

/** A content mod can expose just the state of its own living entity. */
@GameTestHolder(TianshuGameTests.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ExternalBodyGameTests {

    /**
     * A provider that owns nothing but a live wolf answers {@code entity.status} with that wolf's state.
     *
     * <p>The answer is awaited in the test tick rather than taken from the calling thread: the carrier reads its
     * entity through the server's task queue, so a synchronous read here would either wait on the thread that owes
     * the answer or throw into it — the first version of this test did exactly that and the run never settled.</p>
     */
    @GameTest(template = "plaza", timeoutTicks = 200)
    public void statusFollowsTheProvidersLiveEntity(GameTestHelper helper) {
        Wolf wolf = helper.spawn(EntityType.WOLF, 1, 2, 1);
        UUID owner = UUID.randomUUID();
        wolf.setOwnerUUID(owner);
        wolf.setHealth(3.0F);
        WolfBody body = new WolfBody(wolf);
        JsonObject args = new JsonObject();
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
        AtomicReference<JsonObject> answer = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        TianshuTools.callJson(BodyStatusTool.ID, args, ToolCaller.player(owner.toString(), false), ToolSide.SERVER)
                .whenComplete((envelope, thrown) -> {
                    if (thrown != null) {
                        failure.compareAndSet(null, thrown);
                    }
                    answer.set(envelope);
                });
        helper.succeedWhen(() -> {
            if (failure.get() != null) {
                throw new AssertionError("entity.status failed: " + failure.get());
            }
            JsonObject reply = answer.get();
            if (reply == null) {
                throw new AssertionError("entity.status has not answered yet");
            }
            if (!reply.get("ok").getAsBoolean()) {
                throw new AssertionError("entity.status refused: " + reply);
            }
            float reported = reply.getAsJsonObject("result").get("health").getAsFloat();
            if (reported != wolf.getHealth()) {
                throw new AssertionError("expected the wolf's live health " + wolf.getHealth() + ", got " + reported);
            }
            unregister.run();
            if (!wolf.isAlive()) {
                throw new AssertionError("withdrawing the provider must leave the wolf in its own world");
            }
            if (EntityActors.resolve(body.id()).isPresent()) {
                throw new AssertionError("the withdrawn provider still resolves the body");
            }
        });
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