package com.rheinmetal.tianshu.weaving.service;

import com.rheinmetal.tianshu.testkit.FakeGameEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * W-RAG-16's contract: one shared search computes the query vector once, however many libraries match.
 *
 * <p>The in-game probe cannot see an embedding count (weaving exposes none to a consumer), so this is
 * where the count is held to account; the acceptance row cites it.</p>
 */
class RagSharedSearchReuseTest {

    @Test
    void sharedSearchEmbedsTheQueryOnce(@TempDir Path dir) {
        FakeGameEnvironment env = new FakeGameEnvironment();
        EmbeddingRuntime runtime = new EmbeddingRuntime();
        AtomicInteger calls = new AtomicInteger();
        runtime.bind(new EmbeddingService() {
            @Override
            public float[] embed(String text) {
                calls.incrementAndGet();
                return new float[]{1.0F, 0.0F, 0.0F, 0.0F};
            }

            @Override
            public float[][] embed(List<String> texts) {
                float[][] batch = new float[texts.size()][];
                for (int i = 0; i < texts.size(); i++) {
                    batch[i] = embed(texts.get(i));
                }
                return batch;
            }

            @Override
            public int getEmbeddingDimension() {
                return 4;
            }
        });
        var executor = Executors.newSingleThreadExecutor();
        LlmRagStorageService storage = new LlmRagStorageService(
                env, dir, "probe", false, executor, null, runtime);
        try {
            storage.registerLibrary("uid.a", "labacc", "SHARED", List.of("probe"));
            storage.registerLibrary("uid.b", "labacc", "SHARED", List.of("probe"));
            storage.registerLibrary("uid.c", "labacc", "SHARED", List.of("probe"));
            for (String uid : List.of("uid.a", "uid.b", "uid.c")) {
                storage.upsert(uid, "entry", "红石与钻石", new float[]{1.0F, 0.0F, 0.0F, 0.0F});
            }
            calls.set(0);
            int libraries = storage.searchSharedByModid("labacc", "红石", 5, 0.1F).size();
            System.out.println("[W-RAG-16] libraries=" + libraries + " query embeddings=" + calls.get());
            assertEquals(3, libraries, "all three shared libraries must be searched");
            assertEquals(1, calls.get(), "one shared search must embed the query once");
            calls.set(0);
            assertEquals(3, storage.searchSharedByTags(List.of("probe"), "红石", 5, 0.1F).size());
            assertEquals(1, calls.get(), "tag selection also shares one embedding across the three libraries");
        } finally {
            try {
                storage.shutdown();
            } finally {
                executor.shutdownNow();
            }
        }
    }
}
