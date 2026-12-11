package com.rheinmetal.tianshu.lab.bridge.presence;

import com.rheinmetal.tianshu.client.host.game.GameInteractionContext;
import com.rheinmetal.tianshu.client.host.game.GameScreenKind;
import com.rheinmetal.tianshu.lab.LabProtocolAdapter;
import com.rheinmetal.tianshu.lab.acceptance.AcceptanceEnvironment;
import com.rheinmetal.tianshu.lab.acceptance.AcceptanceOutcome;
import com.rheinmetal.tianshu.lab.acceptance.PresenceAcceptanceCase;
import com.rheinmetal.tianshu.lab.bridge.intake.LabDialogueProbe;
import com.rheinmetal.tianshu.lab.LabParticipants;
import com.rheinmetal.tianshu.presence.PresenceReplyPublisher;
import com.rheinmetal.tianshu.presence.PresenceActivityPublisher;
import com.rheinmetal.tianshu.presence.PresenceProtocolAdapter;
import com.rheinmetal.tianshu.presence.payload.*;
import com.rheinmetal.tianshu.presence.protocol.*;
import com.rheinmetal.tianshu.protocol.*;
import com.rheinmetal.tianshu.protocol.adapter.AbstractProtocolAdapter;
import com.rheinmetal.tianshu.protocol.adapter.AdapterDefaults;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueSessionEventType;
import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;
import com.rheinmetal.tianshu.protocol.payload.FactValue;
import com.rheinmetal.tianshu.protocol.runtime.ModuleRuntimeAccess;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** One external client of the public Presence contract for the lifetime of a Lab session. */
public final class LabPresenceProbe extends AbstractProtocolAdapter implements PresenceAcceptanceCase.Probe {
    private static final String SOURCE = LabProtocolAdapter.MODULE_ID;
    private static final long TIMEOUT_MS = 5_000;
    private final PresenceActivityPublisher publisher;
    private final PresenceReplyPublisher replyPublisher;
    private final LabReplyDemo demo;
    private volatile PresenceInteractionContextPayload interaction;
    private volatile Consumer<TianshuEnvelope> observer;

    public LabPresenceProbe(ModuleRuntimeAccess runtime) {
        super(SOURCE, SOURCE, runtime, AdapterDefaults.standard());
        publisher = new PresenceActivityPublisher(runtime, SOURCE);
        replyPublisher = new PresenceReplyPublisher(runtime, SOURCE);
        demo = new LabReplyDemo(replyPublisher, PresenceAcceptanceCase.REPLY::label, () -> {
            var game = AcceptanceEnvironment.gameContext();
            return game != null && game.captureInteraction().screenKind() == GameScreenKind.NONE;
        });
        observe(PresenceTopics.REPLY, PresencePayloadTypes.REPLY, PresenceReplyPayload.class);
        observe(PresenceTopics.ACTIVITY, PresencePayloadTypes.ACTIVITY, PresenceActivityPayload.class);
        observe(PresenceTopics.PARTNER, PresencePayloadTypes.PARTNER, PresencePartnerPayload.class);
        subscribeTopic(PresenceTopics.WORLD_EVENT, PayloadType.CUSTOM, PresenceWorldEventPayload.class,
                BrokerType.BOUNDED_QUEUE, EnumSet.of(PacketType.EVENT), Priority.LOW, (event, context) -> {
                    var payload = (PresenceWorldEventPayload) event.payload();
                    LabWorldEventLog.aggregate(event.header().sourceId(), payload.eventType(), payload.playerId(),
                            payload.dimensionId(), payload.totalCount());
                    int index = 0;
                    for (var occurrence : payload.occurrences()) {
                        LabWorldEventLog.group(index++, occurrence.count(), occurrence.values());
                    }
                    notifyObserver(event);
                });
        LabWorldEventLog.subscribed(PresenceTopics.WORLD_EVENT);
        subscribeTopic(PresenceTopics.INTERACTION_CONTEXT, PresencePayloadTypes.INTERACTION_CONTEXT,
                PresenceInteractionContextPayload.class, BrokerType.BOUNDED_QUEUE, EnumSet.of(PacketType.EVENT),
                Priority.LOW, (e, c) -> {
                    if (PresenceProtocolAdapter.SOURCE_ID.equals(e.header().sourceId())) {
                        interaction = (PresenceInteractionContextPayload) e.payload();
                    }
                });
    }

    private void observe(String topic, PayloadType type, Class<? extends ITianshuPayload> payloadClass) {
        subscribeTopic(topic, type, payloadClass, BrokerType.BOUNDED_QUEUE, EnumSet.of(PacketType.EVENT),
                Priority.LOW, (event, context) -> notifyObserver(event));
    }

    private void notifyObserver(TianshuEnvelope event) {
        Consumer<TianshuEnvelope> active = observer;
        if (active != null) {
            active.accept(event);
        }
    }

    @Override
    public boolean replyDemoEnabled() {
        return demo.enabled();
    }

    @Override
    public void setReplyDemoEnabled(boolean enabled) {
        demo.setEnabled(enabled);
    }

    @Override
    public synchronized AcceptanceOutcome check(PresenceAcceptanceCase test, String player) throws Exception {
        try {
            return switch (test) {
                case QUERY -> queryFacts(test, player);
                case INTERACTION -> interaction(test, player);
                case ACTIVITY -> activities(test);
                case WORLD -> world(test);
                case PARTNER -> partner(test);
                case REPLY -> replies(test);
            };
        } finally {
            observer = null;
        }
    }

    private AcceptanceOutcome queryFacts(PresenceAcceptanceCase test, String player) throws Exception {
        Set<String> required = availableFacts();
        Set<String> supplied = new HashSet<>();
        require(runtime().capabilityProviderCount(PresenceCapabilities.QUERY_CONTEXT) == 1,
                PresenceCapabilities.QUERY_CONTEXT);
        for (String fact : PresenceContextFactIds.ALL) {
            supplied.addAll(query(player, List.of(fact)));
        }
        Set<String> all = query(player, PresenceContextFactIds.ALL);
        required.retainAll(availableFacts());
        require(all.containsAll(required) && supplied.containsAll(required), "all=" + all + ", single=" + supplied);
        query(player, List.of());
        require(query(player, List.of("lab.unknown")).isEmpty(), "lab.unknown");
        String detail = "single=" + supplied + ", all=" + all;
        if (!all.containsAll(PresenceContextFactIds.ALL) || !supplied.containsAll(PresenceContextFactIds.ALL)) {
            return AcceptanceOutcome.skip(test.id(), test.title(), test.label("fact_fixture") + " " + detail);
        }
        return test.pass(detail);
    }

    private static Set<String> availableFacts() {
        return AcceptanceEnvironment.readGame(game -> {
            var available = new HashSet<>(Set.of(PresenceContextFactIds.PLAYER_STATUS, PresenceContextFactIds.WORLD_ENVIRONMENT));
            var live = game.captureInteraction();
            if (!live.heldItemId().isEmpty() || !live.equippedItemIds().isEmpty() || live.crosshair().present()
                    || live.useKeyDown() || live.attackKeyDown() || live.sneaking() || live.screenKind() != GameScreenKind.NONE) {
                available.add(PresenceContextFactIds.INTERACTION_CONTEXT);
            }
            if (!game.captureInventory().isEmpty()) {
                available.add(PresenceContextFactIds.PLAYER_INVENTORY);
            }
            var gear = game.captureEquipment();
            if (gear.mainHand() != null || gear.offHand() != null || gear.helmet() != null || gear.chestplate() != null
                    || gear.leggings() != null || gear.boots() != null || gear.armorPoints() > 0) {
                available.add(PresenceContextFactIds.PLAYER_EQUIPMENT);
            }
            if (!game.captureEffects().isEmpty()) {
                available.add(PresenceContextFactIds.PLAYER_ACTIVE_EFFECTS);
            }
            return available;
        });
    }

    private Set<String> query(String player, List<String> requested) throws Exception {
        String id = UUID.randomUUID().toString();
        var payload = new PresenceContextQueryPayload(id, "", "", player, "", "", "", List.of(),
                System.currentTimeMillis(), requested);
        TianshuEnvelope request = buildRequestCapability(PresenceCapabilities.QUERY_CONTEXT,
                PresencePayloadTypes.CONTEXT_QUERY, payload);
        var response = new CompletableFuture<TianshuEnvelope>();
        registerResponseHandler(request.envelopeId(), PresencePayloadTypes.CONTEXT_SNAPSHOT,
                PresenceContextSnapshotPayload.class, BrokerType.BOUNDED_QUEUE, EnumSet.of(PacketType.RESPONSE),
                Priority.LOW, (e, c) -> response.complete(e));
        try {
            submitPrepared(request);
            TianshuEnvelope envelope = response.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
            require(request.envelopeId().equals(envelope.parentId())
                    && PresenceProtocolAdapter.SOURCE_ID.equals(envelope.header().sourceId()), requested.toString());
            var result = (PresenceContextSnapshotPayload) envelope.payload();
            require(id.equals(result.requestId()) && result.success() && result.errorCode().isEmpty(),
                    requested + " " + result.errorCode());
            Set<String> received = new HashSet<>();
            for (var fact : result.facts()) {
                require(requested.contains(fact.factId()) && received.add(fact.factId()) && !fact.fields().isEmpty(),
                        requested + " -> " + fact.factId());
                verifyFact(fact, player);
            }
            return received;
        } finally {
            unregisterResponseHandlers(request.envelopeId());
        }
    }

    private static void verifyFact(PresenceContextSnapshotPayload.FactPayload fact, String player) {
        String field;
        Class<? extends FactValue> type;
        switch (fact.factId()) {
            case PresenceContextFactIds.INTERACTION_CONTEXT -> {
                require(fact.field("playerId") != null
                        && new FactValue.Identifier(player).equals(fact.field("playerId").value()), fact.factId());
                field = "dimensionId";
                type = FactValue.Identifier.class;
            }
            case PresenceContextFactIds.PLAYER_STATUS -> { field = "maxHealth"; type = FactValue.Number.class; }
            case PresenceContextFactIds.PLAYER_INVENTORY -> { field = "item"; type = FactValue.Record.class; }
            case PresenceContextFactIds.PLAYER_EQUIPMENT -> { field = "armorPoints"; type = FactValue.Count.class; }
            case PresenceContextFactIds.PLAYER_ACTIVE_EFFECTS -> { field = "effect"; type = FactValue.Record.class; }
            case PresenceContextFactIds.WORLD_ENVIRONMENT -> { field = "biomeId"; type = FactValue.Identifier.class; }
            default -> throw new IllegalStateException(fact.factId());
        }
        var value = fact.field(field);
        require(value != null && type.isInstance(value.value()), fact.factId() + "." + field);
    }

    private AcceptanceOutcome interaction(PresenceAcceptanceCase test, String player) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
        do {
            boolean matches = Boolean.TRUE.equals(AcceptanceEnvironment.readGame(game -> {
                var received = interaction;
                GameInteractionContext live = game.captureInteraction();
                return received != null && player.equals(received.playerId())
                        && live.dimensionId().equals(received.dimensionId())
                        && live.heldItemId().equals(received.heldItemId())
                        && live.crosshair().present() == received.crosshairHit()
                        && live.crosshair().entityId().equals(received.crosshairEntityId())
                        && live.crosshair().entityTypeId().equals(received.crosshairEntityTypeId())
                        && live.equippedItemIds().equals(received.equippedItemIds())
                        && live.screenKind().name().equals(received.screenKind().name())
                        && live.useKeyDown() == received.interactionKeyDown()
                        && live.sneaking() == received.sneaking();
            }));
            if (matches) {
                return test.pass(PresenceTopics.INTERACTION_CONTEXT);
            }
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException(PresenceTopics.INTERACTION_CONTEXT + " / " + player);
    }

    private AcceptanceOutcome activities(PresenceAcceptanceCase test) throws Exception {
        String id = UUID.randomUUID().toString();
        var events = watch(e -> SOURCE.equals(e.header().sourceId())
                && e.payload() instanceof PresenceActivityPayload a && id.equals(a.activityId()));
        for (var kind : PresenceActivityPublisher.Kind.values()) {
            var expected = PresenceActivityType.valueOf(kind.name());
            if (!expected.publisherModuleId().isEmpty()) {
                continue;
            }
            try {
                publisher.publish(id, kind, true, TIMEOUT_MS);
                var started = (PresenceActivityPayload) take(events, kind.name()).payload();
                require(started.activityType() == expected && started.action() == PresenceActivityAction.STARTED
                        && started.ttlMillis() == TIMEOUT_MS, started.toString());
            } finally {
                publisher.publish(id, kind, false, 0L);
            }
            var ended = (PresenceActivityPayload) take(events, kind.name()).payload();
            require(ended.activityType() == expected && ended.action() == PresenceActivityAction.ENDED
                    && ended.ttlMillis() == 0, ended.toString());
        }
        return test.pass(PresenceTopics.ACTIVITY);
    }

    private AcceptanceOutcome replies(PresenceAcceptanceCase test) throws Exception {
        // Lab observes the wire too. Its own subscription alone must never qualify as a receiver.
        require(runtime().topicSubscriberCount(PresenceTopics.REPLY) >= 2, PresenceTopics.REPLY);
        String turn = UUID.randomUUID().toString();
        var events = watch(e -> SOURCE.equals(e.header().sourceId())
                && e.payload() instanceof PresenceReplyPayload r && turn.equals(r.message().turnId()));
        long now = System.currentTimeMillis();
        var player = new PresenceReplyPayload.Message(turn, "player", PresenceReplyPayload.Role.PLAYER,
                test.label("reply_player"), "", now);
        var partner = new PresenceReplyPayload.Message(turn, "partner", PresenceReplyPayload.Role.PARTNER,
                test.label("reply_long_name"), "minecraft:textures/item/spyglass.png", now);
        String question = test.label("reply_question");
        replyPublisher.publish(new PresenceReplyPayload(player, 0, PresenceReplyPayload.Phase.COMPLETE, question));
        expectReply(events, player, 0, PresenceReplyPayload.Phase.COMPLETE, question);

        String body = test.label("reply_body");
        long sequence = 0;
        try (var stream = replyPublisher.stream(partner)) {
            for (int start = 0; start < body.length();) {
                int end = start;
                for (int i = 0; i < 4 && end < body.length(); i++) {
                    end += Character.charCount(body.codePointAt(end));
                }
                String chunk = body.substring(start, end);
                stream.append(chunk);
                expectReply(events, partner, ++sequence, PresenceReplyPayload.Phase.APPEND, chunk);
                start = end;
                Thread.sleep(120);
            }
            stream.complete(body);
        }
        expectReply(events, partner, ++sequence, PresenceReplyPayload.Phase.COMPLETE, body);
        // A second identity proves cancellation cannot close the completed message from the same turn.
        var interrupted = new PresenceReplyPayload.Message(turn, "cancel", PresenceReplyPayload.Role.PARTNER,
                test.label("reply_cancel_name"), "", now);
        String partial = test.label("reply_partial");
        try (var stream = replyPublisher.stream(interrupted)) {
            stream.append(partial);
            expectReply(events, interrupted, 1, PresenceReplyPayload.Phase.APPEND, partial);
            Thread.sleep(1100);
        }
        expectReply(events, interrupted, 2, PresenceReplyPayload.Phase.CANCEL, "");
        return test.pass("source=" + SOURCE + ", turn=" + turn + ", chunks=" + (sequence - 1)
                + ", PLAYER/COMPLETE, PARTNER/APPEND+COMPLETE, PARTNER/APPEND+CANCEL");
    }

    private static void expectReply(ArrayBlockingQueue<TianshuEnvelope> events, PresenceReplyPayload.Message message,
                                    long sequence, PresenceReplyPayload.Phase phase, String text) throws Exception {
        var actual = (PresenceReplyPayload) take(events, message.messageId() + "/" + phase).payload();
        require(actual.message().equals(message) && actual.sequence() == sequence
                && actual.phase() == phase && actual.text().equals(text), actual.toString());
    }

    private AcceptanceOutcome world(PresenceAcceptanceCase test) throws Exception {
        // A private kind isolates the fixture from other consumers' gameplay and real pickup statistics.
        String kind = "lab.acceptance.world";
        String player = UUID.randomUUID().toString();
        String dimension = "lab:fixture";
        var events = watch(e -> PresenceProtocolAdapter.SOURCE_ID.equals(e.header().sourceId())
                && e.payload() instanceof PresenceWorldEventPayload w && kind.equals(w.eventType())
                && player.equals(w.playerId()));
        var first = Map.of("sample", "a");
        var second = Map.of("sample", "b");
        for (var group : List.of(first, first, second)) {
            publishTopic(WorldEventPayload.TOPIC, PayloadType.CUSTOM,
                    new WorldEventPayload(kind, player, dimension, group, System.currentTimeMillis()));
        }
        var result = (PresenceWorldEventPayload) take(events, PresenceTopics.WORLD_EVENT).payload();
        var expected = Set.of(new PresenceWorldEventPayload.Occurrence(2, first),
                new PresenceWorldEventPayload.Occurrence(1, second));
        require(dimension.equals(result.dimensionId()) && result.totalCount() == 3
                && result.occurrences().size() == 2 && expected.equals(Set.copyOf(result.occurrences())),
                result.occurrences().toString());
        return test.pass("groups=2, total=3");
    }

    private AcceptanceOutcome partner(PresenceAcceptanceCase test) throws Exception {
        var dialogue = LabDialogueProbe.acquire().orElse(null);
        if (dialogue == null || !dialogue.control().participantsRegistered()) {
            return test.skip("no_participants");
        }
        String unavailable = dialogue.unavailableReason();
        if (!unavailable.isEmpty()) {
            return AcceptanceOutcome.skip(test.id(), test.title(), unavailable);
        }
        var control = dialogue.control();
        var words = LabParticipants.parseList(control.wakeWords());
        long duration = control.holdTier().durationMillis();
        if (words.isEmpty() || duration == 0 || control.sessionHeld() || !control.autoRelease()) {
            return test.skip("no_lease_fixture");
        }
        var events = watch(e -> com.rheinmetal.tianshu.ia.IaProtocolAdapter.SOURCE_ID.equals(e.header().sourceId())
                && e.payload() instanceof PresencePartnerPayload p
                && p.present() && SOURCE.equals(p.moduleId()) && p.hasLease());
        long mark = dialogue.sessionMark();
        require(dialogue.inject(words.get(0)), "inject");
        var claim = dialogue.awaitSession(mark, event -> event.eventType() == DialogueSessionEventType.CONVERSATION_CLAIMED,
                TIMEOUT_MS).orElseThrow(() -> new IllegalStateException("CONVERSATION_CLAIMED"));
        require(SOURCE.equals(claim.ownerModuleId()), claim.ownerModuleId());
        String icon = switch (claim.ownerParticipantId()) {
            case LabParticipants.ALPHA -> LabParticipants.alpha("", List.of(), control.holdTier()).icon();
            case LabParticipants.BETA -> LabParticipants.beta("", control.heldItemId(), control.holdTier()).icon();
            case LabParticipants.GAMMA -> LabParticipants.gamma("", words, control.holdTier()).icon();
            default -> throw new IllegalStateException(claim.ownerParticipantId());
        };
        var marker = (PresencePartnerPayload) take(events, PresenceTopics.PARTNER).payload();
        require(claim.playerId().equals(marker.playerId()) && claim.ownerParticipantId().equals(marker.participantId())
                && icon.equals(marker.icon()) && !marker.defaultOwner() && duration == marker.holdDurationMillis()
                && marker.holdUntilMillis() > marker.updatedAtMillis()
                && marker.holdUntilMillis() - marker.updatedAtMillis() <= duration, marker.toString());
        return test.pass(marker.participantId() + " " + marker.icon() + " " + duration + "ms");
    }

    private ArrayBlockingQueue<TianshuEnvelope> watch(Predicate<TianshuEnvelope> filter) {
        var queue = new ArrayBlockingQueue<TianshuEnvelope>(16);
        observer = e -> {
            if (filter.test(e)) {
                queue.offer(e);
            }
        };
        return queue;
    }

    private static TianshuEnvelope take(ArrayBlockingQueue<TianshuEnvelope> queue, String expected) throws Exception {
        var next = queue.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS);
        require(next != null, expected);
        return next;
    }

    private static void require(boolean condition, String evidence) {
        if (!condition) {
            throw new IllegalStateException(evidence);
        }
    }
}
