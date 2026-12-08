package com.rheinmetal.tianshu.echo;

import com.rheinmetal.tianshu.echo.runtime.TtsFailureCode;
import com.rheinmetal.tianshu.testkit.LangShards;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The settings page renders keys and lets the host resolve them, so a key the module never ships
 * reaches the player as its raw id. These checks tie the key set to the code that computes it:
 * adding a failure code without its text fails here instead of in the UI.
 */
class TtsLanguageCoverageTest {
    private static final String FAILURE_PREFIX = "tianshu.gui.tts.failure.";

    @Test
    void everyFailureCodeHasTextInBothLanguages() {
        Set<String> missing = new TreeSet<>();
        for (String language : List.of(LangShards.ZH_CN, LangShards.EN_US)) {
            Set<String> keys = LangShards.keys(language);
            for (TtsFailureCode code : TtsFailureCode.values()) {
                String key = FAILURE_PREFIX + code.name().toLowerCase(Locale.ROOT);
                if (!keys.contains(key)) {
                    missing.add(language + ": " + key);
                }
            }
        }
        assertTrue(missing.isEmpty(), "Failure codes without text: " + missing);
    }
}
