package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Zonos3TakeTest {
    private static final int BOOKS = 3;
    private static final int STOP = 4096;

    @Test
    void matchesTheReferenceForEveryShapeOfEndOfSpeech() throws Exception {
        JsonObject fixture = Zonos3Fixtures.json("take-fixture.json");
        int codebooks = fixture.get("n_codebooks").getAsInt();
        int eoa = fixture.get("eoa_id").getAsInt();
        int overlap = fixture.get("overlapFrames").getAsInt();

        for (JsonElement value : fixture.getAsJsonArray("cases")) {
            JsonObject entry = value.getAsJsonObject();
            String name = entry.get("name").getAsString();
            int[][] rows = Zonos3Fixtures.rows(entry.getAsJsonArray("rows"));
            int[][] prefill = Zonos3Fixtures.rows(entry.getAsJsonArray("prefill"));
            int[][] expected = Zonos3Fixtures.rows(entry.getAsJsonArray("codes"));
            JsonElement eos = entry.get("eosFrame");
            if (eos != null && !eos.isJsonNull()) {
                // A stop supplied as an aligned frame is equivalent to that row's undelayed codebook stopping.
                rows[eos.getAsInt()][0] = eoa;
            }
            for (int block : new int[]{0, 1, 6}) {
                List<int[]> decoded = new ArrayList<>();
                Zonos3Take take = new Zonos3Take(prefill, overlap, codebooks, eoa, block,
                        codes -> decoded.addAll(Arrays.asList(codes)));
                for (int[] row : rows) {
                    take.append(row);
                }
                assertEquals(expected.length, take.finish(), name);
                assertArrayEquals(expected, decoded.toArray(int[][]::new), name);
            }
        }
    }

    @Test
    void releasesCompleteBlocksDuringGenerationAndOnlyTheRemainderAtTheLimit() throws Exception {
        int[][] frames = frames(16);
        int[][] delayed = Zonos3PromptBuilder.shear(frames, -1, frames.length + BOOKS - 1);
        int[][] prefill = Arrays.copyOf(delayed, 3);

        for (int block : new int[]{0, 6}) {
            List<int[][]> blocks = new ArrayList<>();
            Zonos3Take take = new Zonos3Take(prefill, 2, BOOKS, STOP, block, blocks::add);
            for (int index = prefill.length; index < delayed.length; index++) {
                take.append(delayed[index]);
                // The first kept frame is at index one. The last book trails by two rows.
                int complete = index - (BOOKS - 1);
                assertEquals(block == 0 ? 0 : complete / block, blocks.size(), "row " + index);
            }
            if (block > 0) {
                assertEquals(12, flatten(blocks).length,
                        "pending audio is not emitted until generation completes");
            }
            assertEquals(15, take.finish());
            assertEquals(block == 0 ? List.of(15) : List.of(6, 6, 3),
                    blocks.stream().map(codes -> codes.length).toList());
            assertArrayEquals(Arrays.copyOfRange(frames, 1, frames.length), flatten(blocks));
        }
    }

    @Test
    void aLaterRowCanMoveTheAlignedEndEarlierWithoutRetractingASentBlock() throws Exception {
        int[][] frames = frames(12);
        int[][] delayed = Zonos3PromptBuilder.shear(frames, -1, frames.length);
        delayed[8][0] = STOP;
        delayed[9][0] = STOP;
        delayed[9][2] = STOP; // The earliest aligned stop is frame 7.
        for (int block : new int[]{0, 1, 6}) {
            List<int[][]> blocks = new ArrayList<>();
            Zonos3Take take = new Zonos3Take(new int[0][], 0, BOOKS, STOP, block, blocks::add);
            for (int index = 0; index < delayed.length; index++) {
                assertEquals(index >= 8, take.append(delayed[index]));
            }
            assertEquals(7, take.finish());
            assertArrayEquals(Arrays.copyOf(frames, 7), flatten(blocks));
        }
    }

    @Test
    void endingInsideALongPrefillNeverPlaysSilenceAlone() throws Exception {
        List<int[][]> blocks = new ArrayList<>();
        Zonos3Take take = new Zonos3Take(frames(10), 10, BOOKS, STOP, 6, blocks::add);
        take.append(new int[]{STOP, 2, 3});
        take.append(new int[]{1, 2, STOP});
        take.append(new int[]{1, 2, 3});
        assertEquals(0, take.finish());
        assertTrue(blocks.isEmpty());
    }

    @Test
    void aDownstreamFailureEscapesAsSoonAsABlockIsReady() throws Exception {
        Zonos3Take take = new Zonos3Take(new int[0][], 0, BOOKS, STOP, 1, codes -> {
            throw new IllegalStateException("decoder failed");
        });
        take.append(new int[]{1, 2, 3});
        take.append(new int[]{4, 5, 6});
        assertThrows(IllegalStateException.class, () -> take.append(new int[]{7, 8, 9}));
    }

    private static int[][] frames(int count) {
        int[][] frames = new int[count][BOOKS];
        for (int index = 0; index < count; index++) {
            for (int book = 0; book < BOOKS; book++) {
                frames[index][book] = index * BOOKS + book;
            }
        }
        return frames;
    }

    private static int[][] flatten(List<int[][]> blocks) {
        return blocks.stream().flatMap(Arrays::stream).toArray(int[][]::new);
    }
}
