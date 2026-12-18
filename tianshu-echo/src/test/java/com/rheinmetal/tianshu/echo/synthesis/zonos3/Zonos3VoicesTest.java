package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Checks that the built-in voices arrive as the release ships them: a name, a 192-value embedding, and the codec codes
 * of that recording.
 *
 * <p>The codes are the half that matters. The reference implementation uses them as the reference prefix and only
 * falls back to the speaker row for a bare embedding, so a voice that lost its codes would still "work" while sounding
 * nothing like the voice it names.</p>
 */
class Zonos3VoicesTest {
    @Test
    void readsEveryVoiceTheIndexDeclares() throws Exception {
        Path modelDir = Zonos3Fixtures.modelDirectory();
        assumeTrue(modelDir != null, "set -Dzonos3.model to the release directory to check the built-in voices");

        Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelDir);
        Zonos3Config config = Zonos3Fixtures.config(files);
        Zonos3Voices voices = Zonos3Voices.load(files.voices("voices.json"), files.voices("voices.safetensors"));

        assertTrue(voices.size() > 0, "the release ships built-in voices");
        assertEquals(voices.size(), voices.names().size(), "every voice is nameable");

        Zonos3Voices.Voice savannah = voices.find("Savannah");
        assertNotNull(savannah, "Savannah is one of the shipped voices");
        assertEquals(config.lm().speakerDimension(), savannah.embedding().length,
                "the embedding is the width the speaker row expects");
        assertTrue(savannah.codes().length > 0, "a voice brings the codes of its recording");
        assertTrue(savannah.codes().length <= config.lm().referenceMaxFrames(),
                "and no more frames than the prompt accepts: " + savannah.codes().length);
        for (int[] frame : savannah.codes()) {
            assertEquals(config.lm().codebooks(), frame.length, "every frame has one code per codebook");
            for (int code : frame) {
                assertTrue(code >= 0 && code < config.lm().codebookSize(), "code " + code + " is out of range");
            }
        }
    }

    @Test
    void findingAVoiceIgnoresCaseAndUnknownNames() throws Exception {
        Path modelDir = Zonos3Fixtures.modelDirectory();
        assumeTrue(modelDir != null, "set -Dzonos3.model to the release directory to check the built-in voices");

        Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelDir);
        Zonos3Voices voices = Zonos3Voices.load(files.voices("voices.json"), files.voices("voices.safetensors"));
        List<String> names = voices.names();
        assumeTrue(!names.isEmpty(), "the release ships built-in voices");

        // A settings file may carry the name in any case, and a stale one may name a voice this release dropped.
        String first = names.get(0);
        assertNotNull(voices.find(first.toUpperCase()), "an upper-cased name still finds the voice");
        assertNotNull(voices.find(first.toLowerCase()), "a lower-cased name still finds the voice");
        assertNull(voices.find("No Such Voice"), "an unknown name is absent rather than an error");
        assertNull(voices.find("  "), "a blank name is absent rather than an error");
    }
}
