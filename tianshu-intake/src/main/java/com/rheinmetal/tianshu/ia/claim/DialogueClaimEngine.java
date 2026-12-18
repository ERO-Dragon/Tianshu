package com.rheinmetal.tianshu.ia.claim;

import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextSnapshot;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextAvailability;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueInteractionHints;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueTargetKind;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueClaim;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueClaimCondition;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueClaimMode;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueClaimOperator;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueClaimProfile;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueClaimRule;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueClaimSource;
import com.rheinmetal.tianshu.ia.model.DialogueArbitrationInput;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueParticipantDescriptor;
import com.rheinmetal.tianshu.ia.contract.IrModuleMatch;
import com.rheinmetal.tianshu.ia.contract.IrObjectMatch;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;

public final class DialogueClaimEngine {
    public List<DialogueClaim> collectLocalClaims(List<DialogueParticipantDescriptor> participants, DialogueArbitrationInput input) {
        return collectLocalClaims(participants, input.interactionHints(), input.contextSnapshot(),
                input.objectMatches(), input.moduleMatches());
    }

    /**
     * The claims a participant would make from the interaction context alone, with no utterance at all.
     *
     * <p>This is the pre-winner path: it runs on every pushed digest, so a wake word or a mentioned entity can
     * never match here — there is no text to match against.</p>
     */
    public List<DialogueClaim> collectLocalClaims(
            List<DialogueParticipantDescriptor> participants,
            DialogueInteractionHints hints,
            DialogueContextSnapshot context
    ) {
        return collectLocalClaims(participants, hints, context, List.of(), List.of());
    }

    private List<DialogueClaim> collectLocalClaims(
            List<DialogueParticipantDescriptor> participants,
            DialogueInteractionHints hints,
            DialogueContextSnapshot context,
            List<IrObjectMatch> objectMatches,
            List<IrModuleMatch> moduleMatches
    ) {
        if (participants == null || participants.isEmpty()) {
            return List.of();
        }
        List<DialogueClaim> claims = new ArrayList<>();
        for (DialogueParticipantDescriptor participant : participants) {
            if (participant == null) {
                continue;
            }
            DialogueClaimProfile profile = participant.claimProfile();
            if (profile.mode() == DialogueClaimMode.DISABLED) {
                continue;
            }
            collectClaim(participant, profile, hints, context, objectMatches, moduleMatches).ifPresent(claims::add);
        }
        return List.copyOf(claims);
    }

    private java.util.Optional<DialogueClaim> collectClaim(
            DialogueParticipantDescriptor participant,
            DialogueClaimProfile profile,
            DialogueInteractionHints hints,
            DialogueContextSnapshot context,
            List<IrObjectMatch> objectMatches,
            List<IrModuleMatch> moduleMatches
    ) {
        DialogueClaimSource source = null;
        StringJoiner reason = new StringJoiner(",");
        for (DialogueClaimRule rule : profile.rules()) {
            List<DialogueClaimCondition> matched = matchedConditions(rule, hints, context, objectMatches, moduleMatches);
            if (matched.isEmpty()) {
                continue;
            }
            if (!rule.ruleId().isBlank()) {
                reason.add(rule.ruleId());
            }
            DialogueClaimSource ruleSource = strongestSource(matched);
            if (source == null || ruleSource.ordinal() > source.ordinal()) {
                source = ruleSource;
            }
        }
        if (source == null) {
            return java.util.Optional.empty();
        }
        String reasonText = reason.length() == 0 ? "hard_claim" : "hard_claim:" + reason;
        return java.util.Optional.of(new DialogueClaim(
                participant.moduleId(), participant.participantId(), source, participant.priority(), reasonText));
    }

    /**
     * The conditions a rule actually matched.
     *
     * <p>{@code ANY} keeps the subset that matched, because the claim's source depends on which of them did:
     * {@code wakeWord OR crosshairEntity} is an utterance claim when only the wake word matched. {@code ALL}
     * either matches every condition or none.</p>
     */
    private List<DialogueClaimCondition> matchedConditions(
            DialogueClaimRule rule,
            DialogueInteractionHints hints,
            DialogueContextSnapshot context,
            List<IrObjectMatch> objectMatches,
            List<IrModuleMatch> moduleMatches
    ) {
        if (rule.conditions().isEmpty()) {
            return List.of();
        }
        if (rule.operator() == DialogueClaimOperator.ANY) {
            return rule.conditions().stream()
                    .filter(condition -> matchesCondition(condition, hints, context, objectMatches, moduleMatches))
                    .toList();
        }
        return rule.conditions().stream().allMatch(condition -> matchesCondition(condition, hints, context, objectMatches, moduleMatches))
                ? rule.conditions()
                : List.of();
    }

    private static DialogueClaimSource strongestSource(List<DialogueClaimCondition> matched) {
        return matched.stream()
                .map(condition -> condition.type().source())
                .max(Comparator.comparingInt(Enum::ordinal))
                .orElse(DialogueClaimSource.UTTERANCE);
    }

    private boolean matchesCondition(
            DialogueClaimCondition condition,
            DialogueInteractionHints hints,
            DialogueContextSnapshot context,
            List<IrObjectMatch> objectMatches,
            List<IrModuleMatch> moduleMatches
    ) {
        return switch (condition.type()) {
            case WAKE_WORD -> matchesAny(condition.values(), triggerWords(moduleMatches));
            case HELD_ITEM -> hasAvailableGameContext(context)
                    && matchesAny(condition.values(), List.of(hints.heldItemId()));
            case EQUIPPED_ITEM -> hasAvailableGameContext(context)
                    && matchesAny(condition.values(), context.equippedItemIds());
            case MENTIONED_ENTITY -> matchesAny(condition.values(), mentionedEntityTypeIds(objectMatches));
            case CROSSHAIR_ENTITY -> hasAvailableGameContext(context)
                    && matchesAny(condition.values(), crosshairEntityTypes(context));
            case INTERACTION_KEY -> hasAvailableGameContext(context) && hints.interactionKeyDown();
            case SNEAKING -> hasAvailableGameContext(context) && hints.sneaking();
        };
    }

    private static boolean hasAvailableGameContext(DialogueContextSnapshot context) {
        return context != null && context.availability() == DialogueContextAvailability.AVAILABLE;
    }

    /**
     * The trigger words the repair step reported, each in the form the player said it.
     *
     * <p>A wake-word condition asks whether the word was said as a module trigger at all. The repair step reports one
     * entry per hit trigger word and no longer separates a module's names from its variants, so the condition is
     * compared against the spoken side of every module match; a word that no module registered still matches
     * nothing, which is what keeps an unrelated utterance from claiming the turn.</p>
     */
    private static List<String> triggerWords(List<IrModuleMatch> moduleMatches) {
        if (moduleMatches == null) {
            return List.of();
        }
        return moduleMatches.stream()
                .filter(match -> IrModuleMatch.KIND_WAKE.equals(match.kind()))
                .map(IrModuleMatch::spokenWord)
                .filter(value -> value != null && !value.isBlank())
                .distinct()
                .toList();
    }

    /**
     * Registry ids of the mentioned objects that are creatures.
     *
     * <p>Decided by the match's own registry kind ({@link IrObjectMatch#entity()}), not by the shape of the id:
     * mentioning {@code minecraft:minecart} as an item must not claim a condition that asks for the entity.</p>
     */
    private static List<String> mentionedEntityTypeIds(List<IrObjectMatch> objectMatches) {
        if (objectMatches == null) {
            return List.of();
        }
        return objectMatches.stream()
                .filter(IrObjectMatch::entity)
                .map(IrObjectMatch::registryId)
                .filter(value -> value != null && !value.isBlank())
                .distinct()
                .toList();
    }

    private static List<String> crosshairEntityTypes(DialogueContextSnapshot context) {
        if (context.crosshairTarget().kind() == DialogueTargetKind.ENTITY) {
            String entityTypeId = context.crosshairTarget().entity().entityTypeId();
            return entityTypeId.isBlank() ? List.of() : List.of(entityTypeId);
        }
        return List.of();
    }

    private static boolean matchesAny(List<String> expected, List<String> actual) {
        if (actual == null || actual.isEmpty()) {
            return false;
        }
        if (expected == null || expected.isEmpty()) {
            return actual.stream().anyMatch(value -> value != null && !value.isBlank());
        }
        return actual.stream().anyMatch(value -> expected.stream().anyMatch(expectedValue -> matchesValue(expectedValue, value)));
    }

    private static boolean matchesValue(String expected, String actual) {
        if (expected == null || expected.isBlank() || actual == null || actual.isBlank()) {
            return false;
        }
        String normalizedExpected = normalize(expected);
        String normalizedActual = normalize(actual);
        if (normalizedExpected.equals(normalizedActual)) {
            return true;
        }
        if (normalizedExpected.endsWith(":*")) {
            return normalizedActual.startsWith(normalizedExpected.substring(0, normalizedExpected.length() - 1));
        }
        return normalizedExpected.startsWith("#") && normalizedActual.equals(normalizedExpected.substring(1));
    }

    private static String normalize(String value) {
        return value.trim().toLowerCase(Locale.ROOT);
    }
}
