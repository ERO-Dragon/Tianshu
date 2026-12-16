package com.rheinmetal.tianshu.mc.command;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.game.CommandApprovals;
import com.rheinmetal.tianshu.api.game.CommandExecutionPort;
import com.rheinmetal.tianshu.api.game.CommandRequest;
import com.rheinmetal.tianshu.api.game.CommandResult;
import com.rheinmetal.tianshu.mc.tool.ToolActor;
import com.rheinmetal.tianshu.mc.tool.ToolActors;
import com.mojang.brigadier.ResultConsumer;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import java.util.concurrent.CompletableFuture;
import java.util.function.IntSupplier;

/**
 * Runs one command as the actor, and only after a human approved that exact line.
 *
 * <p>Two things this deliberately does not do. It does not try to work out whether the command's <em>arguments</em> name
 * someone else: that needs the semantics of every command in every mod, and getting it wrong would turn "only on
 * yourself" into a false sense of safety. Instead the approval names the exact line, and the human reading it is the
 * decision. And it does not raise the permission level on its own: the server's setting decides what the actor may do,
 * and the approval only says "this line, this once".</p>
 *
 * <p>The source entity is the actor, so commands that act on their source (gamemode, effect clear, spawnpoint) act on the
 * actor without being told to.</p>
 */
public final class CommandExecutionSource implements CommandExecutionPort {

    private final MinecraftServer server;
    private final CommandApprovals approvals;
    private final IntSupplier permissionLevel;

    public CommandExecutionSource(MinecraftServer server, CommandApprovals approvals, IntSupplier permissionLevel) {
        this.server = server;
        this.approvals = approvals == null ? CommandApprovals.shared() : approvals;
        this.permissionLevel = permissionLevel == null ? () -> 0 : permissionLevel;
    }

    @Override
    public CompletableFuture<CommandResult> run(ActorRef actor, CommandRequest request) {
        // Commands must run on the server thread, but hopping there when we are already there costs a deadlock: a caller
        // that blocks on the result from the same thread waits for a task queued behind itself.
        if (server.isSameThread()) {
            return CompletableFuture.completedFuture(runNow(actor, request));
        }
        return CompletableFuture.supplyAsync(() -> runNow(actor, request), server);
    }

    private CommandResult runNow(ActorRef actor, CommandRequest request) {
        if (request == null || request.line().isBlank()) {
            return CommandResult.rejected("a command.run call needs a command line");
        }
        ToolActor holder = ToolActors.resolve(server, actor).orElse(null);
        if (holder == null) {
            return CommandResult.rejected(actor.kind() == ActorRef.Kind.BODY
                    ? "the agent body is not present"
                    : "the player is not online");
        }
        Entity entity = holder.living();
        if (entity == null) {
            return CommandResult.rejected("that actor has no entity in the world to run a command as");
        }
        String actorKey = actor.kind() + ":" + actor.id();
        if (!request.hasApproval()) {
            String token = approvals.request(actorKey, request.line());
            return CommandResult.pending(token, "this command needs an operator's approval: /tianshu approve " + token);
        }
        var consumed = approvals.consume(request.approval(), actorKey, request.line());
        if (consumed.isEmpty()) {
            return CommandResult.rejected("that approval is unknown, expired, already used, or was given for another "
                    + "command");
        }
        return execute(entity, consumed.get());
    }

    private CommandResult execute(Entity entity, String line) {
        RecordingSource recording = new RecordingSource();
        ServerLevel level = entity.level() instanceof ServerLevel serverLevel ? serverLevel : null;
        if (level == null) {
            return CommandResult.rejected("that actor is not in a server level");
        }
        int levelId = Math.max(0, Math.min(4, permissionLevel.getAsInt()));
        CommandSourceStack stack = new CommandSourceStack(
                recording,
                Vec3.atCenterOf(entity.blockPosition()),
                Vec2.ZERO,
                level,
                levelId,
                entity.getName().getString(),
                entity.getDisplayName(),
                server,
                entity).withCallback(recording);
        try {
            server.getCommands().performPrefixedCommand(stack, line);
            return recording.result(levelId);
        } catch (RuntimeException failure) {
            return CommandResult.rejected("the command failed: "
                    + (failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage())
                    + levelHint(levelId));
        }
    }

    /**
     * Brigadier reports a command whose requirement fails as unknown, so a low level looks like a typo.
     *
     * <p>Saying which number to change is the difference between "the platform is broken" and "raise the setting".</p>
     */
    private static String levelHint(int level) {
        return level >= 4 ? "" : " (commands run at permission level " + level
                + "; raise command_permission_level if this one needs more)";
    }

    /**
     * Explicit results take priority. A function without a return value only sends success feedback.
     *
     * <p>This generation reports results through Brigadier's own {@link ResultConsumer}; the narrower
     * {@code CommandResultCallback} is the 1.20.2 shape of the same thing.</p>
     */
    private static final class RecordingSource implements CommandSource, ResultConsumer<CommandSourceStack> {

        private final StringBuilder text = new StringBuilder();
        private Integer successfulResult;
        private boolean failed;
        private boolean successChannel;
        private boolean successFeedback;

        @Override
        public void onCommandComplete(CommandContext<CommandSourceStack> context, boolean success, int result) {
            // A fork may succeed for only some targets. Zero is a valid success.
            if (success) {
                successfulResult = result;
            } else {
                failed = true;
            }
        }

        @Override
        public void sendSystemMessage(Component message) {
            // CommandSourceStack checks the channel before delivery, even for suppressed feedback.
            successFeedback = successChannel;
            successChannel = false;
            if (message == null) {
                return;
            }
            String line = message.getString();
            if (!line.isBlank()) {
                text.append(line).append('\n');
            }
        }

        @Override
        public boolean acceptsSuccess() {
            successChannel = true;
            return true;
        }

        @Override
        public boolean acceptsFailure() {
            successChannel = false;
            return true;
        }

        @Override
        public boolean shouldInformAdmins() {
            return false;
        }

        private CommandResult result(int level) {
            String output = text.toString().trim();
            if (successfulResult != null) {
                return CommandResult.executed(output.isEmpty() ? successfulResult.toString() : output);
            }
            if (!failed && successFeedback) {
                return CommandResult.executed(output);
            }
            String reason = output.isEmpty() ? "the command was refused" : output;
            return CommandResult.rejected(failed ? reason : reason + levelHint(level));
        }
    }
}
