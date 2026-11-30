package com.rheinmetal.tianshu.lab.bridge.presence;

import com.rheinmetal.tianshu.api.assembly.TickSignals;
import com.rheinmetal.tianshu.presence.PresenceReplyPublisher;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload.Message;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload.Role;

import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** A world-scoped visual fixture. Only the client tick advances the two independent streams. */
final class LabReplyDemo {
    private static final long CHUNK_MS = 200;
    private static final long READ_MS = 4000;
    private final PresenceReplyPublisher sender;
    private final Function<String, String> label;
    private final BooleanSupplier hudVisible;
    private TickSignals.Subscription tick;
    private Line first;
    private Line second;
    private String turn;
    private int round;
    private long nextStep;
    private long secondStart;

    LabReplyDemo(PresenceReplyPublisher sender, Function<String, String> label, BooleanSupplier hudVisible) {
        this.sender = sender;
        this.label = label;
        this.hudVisible = hudVisible;
    }

    synchronized boolean enabled() {
        return tick != null;
    }

    synchronized void setEnabled(boolean enabled) {
        if (enabled == enabled()) return;
        if (enabled) {
            round = 0;
            nextStep = 0;
            tick = TickSignals.subscribe(TickSignals.TICK, this::advance);
        } else {
            tick.close();
            tick = null;
            if (first != null) first.stream.close();
            if (second != null) second.stream.close();
            first = second = null;
            turn = null;
        }
    }

    private synchronized void advance(long now) {
        if (tick == null || now < nextStep) return;
        nextStep = now + CHUNK_MS;
        if (!hudVisible.getAsBoolean()) return;
        if (turn == null) {
            turn = UUID.randomUUID().toString();
            Message player = new Message(turn, "player", Role.PLAYER, label.apply("reply_player"), "", now);
            sender.publish(new PresenceReplyPayload(player, 0, PresenceReplyPayload.Phase.COMPLETE,
                    label.apply(round == 0 ? "reply_question" : "demo_question")));
            nextStep = now + 1400;
            return;
        }
        if (first == null) {
            first = line("scout", "reply_long_name", "minecraft:textures/item/spyglass.png",
                    round == 0 ? "demo_ridge" : "demo_route", now);
            secondStart = now + 800;
        }
        if (second == null && now >= secondStart) {
            second = line("guide", "demo_guide", "minecraft:textures/item/compass_00.png",
                    round == 0 ? "demo_landmark" : "demo_camp", now);
        }
        first.advance();
        if (second != null) {
            second.advance();
            if (first.done() && second.done()) {
                first = second = null;
                turn = null;
                round = 1 - round;
                nextStep = now + READ_MS;
            }
        }
    }

    private Line line(String id, String name, String icon, String body, long now) {
        var message = new Message(turn, id, Role.PARTNER, label.apply(name), icon, now);
        return new Line(sender.stream(message), label.apply(body));
    }

    private static final class Line {
        final PresenceReplyPublisher.Stream stream;
        final String body;
        int offset;

        Line(PresenceReplyPublisher.Stream stream, String body) {
            this.stream = stream;
            this.body = body;
        }

        void advance() {
            if (done()) return;
            int end = body.offsetByCodePoints(offset, 1);
            if (end < body.length()) end = body.offsetByCodePoints(end, 1);
            stream.append(body.substring(offset, end));
            offset = end;
            if (done()) stream.complete(body);
        }

        boolean done() {
            return offset == body.length();
        }
    }
}
