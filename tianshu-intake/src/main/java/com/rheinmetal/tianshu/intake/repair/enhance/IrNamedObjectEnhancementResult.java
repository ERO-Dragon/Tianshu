package com.rheinmetal.tianshu.intake.repair.enhance;

import com.rheinmetal.tianshu.ia.contract.IrObjectMatch;

import java.util.List;

/**
 * Output of the named-object enhancement of one utterance.
 *
 * <p>It is two facts, not four parallel lists: the sentence as it should be read (with the object words
 * the ASR misheard repaired and the rest of the utterance untouched) and the objects that were matched.
 * Every match carries its own spoken word and registry id, which is what keeps the pairing correct when
 * an id has no display name or two ids share one name.</p>
 *
 * @param repairedText the whole utterance with matched object words repaired; never a resource id
 * @param matches one entry per matched object, in match order
 */
public record IrNamedObjectEnhancementResult(String repairedText, List<IrObjectMatch> matches) {
    public IrNamedObjectEnhancementResult {
        if (repairedText == null) {
            repairedText = "";
        }
        repairedText = repairedText.trim();
        matches = matches == null ? List.of() : List.copyOf(matches);
    }

    public static IrNamedObjectEnhancementResult empty(String repairedText) {
        return new IrNamedObjectEnhancementResult(repairedText, List.of());
    }

    /** Whether any named object was matched; the list is the answer, this only names the question. */
    public boolean matched() {
        return !matches.isEmpty();
    }
}
