package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Checks the cut between generation and the vocoder against the reference's own answers.
 *
 * <p>Two things make this worth pinning down. The end of speech is the frame of the <em>earliest</em> stop token, and
 * the codebooks lag each other, so the kept rows have to be un-sheared before decoding. Getting either wrong yields
 * audio that starts or ends in the wrong place, which is easy to miss by ear on a short clip.</p>
 */
class Zonos3TakeTest {
    @Test
    void matchesTheReferenceForEveryShapeOfEndOfSpeech() throws Exception {
        JsonObject fixture = Zonos3Fixtures.json("take-fixture.json");
        int codebooks = fixture.get("n_codebooks").getAsInt();
        int pad = fixture.get("audio_pad_id").getAsInt();
        int eoa = fixture.get("eoa_id").getAsInt();
        int overlap = fixture.get("overlapFrames").getAsInt();

        var cases = fixture.getAsJsonArray("cases");
        for (int index = 0; index < cases.size(); index++) {
            JsonObject entry = cases.get(index).getAsJsonObject();
            String name = entry.get("name").getAsString();
            JsonElement eosElement = entry.get("eosFrame");
            int eosFrame = eosElement == null || eosElement.isJsonNull() ? -1 : eosElement.getAsInt();
            int[][] rows = Zonos3Fixtures.rows(entry.getAsJsonArray("rows"));
            int[][] prefill = Zonos3Fixtures.rows(entry.getAsJsonArray("prefill"));
            int[][] expected = Zonos3Fixtures.rows(entry.getAsJsonArray("codes"));

            Zonos3Take take = Zonos3Take.take(rows, eosFrame, prefill, overlap, codebooks, pad, eoa);
            assertEquals(entry.get("start").getAsInt(), take.start(), name + ": start frame");
            assertEquals(expected.length, take.codes().length, name + ": frame count");
            for (int frame = 0; frame < expected.length; frame++) {
                assertArrayEquals(expected[frame], take.codes()[frame], name + ": frame " + frame);
            }
        }
    }

    @Test
    void anEmptyTakeIsReportedRatherThanDecoded() {
        int codebooks = 3;
        int pad = 9;
        // Everything before the end-of-audio frame is prefill, so nothing is left to decode.
        int[][] prefill = {{1, 2, 3}, {4, 5, 6}};
        int[][] rows = {{7, 8, 9}};
        Zonos3Take take = Zonos3Take.take(rows, 2, prefill, 1, codebooks, pad, 8);
        assertEquals(0, take.codes().length, "a take that ends inside the prefill has no frames");
        assertEquals(1, take.start(), "the start frame still reports where the take began");
    }
}
