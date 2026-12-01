package com.rheinmetal.tianshu.weaving.service;

import com.rheinmetal.tianshu.api.IGameEnvironment;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;

/**
 * Persistent RAG storage and library registry.
 *
 * <p>This is the module's retrieval data plane: it owns entries, vectors, libraries and the hybrid
 * search over them. Prompt injection is not part of it — a caller retrieves here and decides itself
 * what to put into a message.</p>
 */
public final class LlmRagStorageService {
    private final EmbeddingRuntime embeddingRuntime;
    private final RagCacheManager cache;
    private final RagLibraryRegistry libraries;

    public LlmRagStorageService(
            IGameEnvironment environment,
            Path cacheDirectory,
            String cacheNamespace,
            boolean persistent,
            Executor searchExecutor,
            RagPersistenceScheduler persistenceScheduler,
            EmbeddingRuntime embeddingRuntime
    ) {
        Objects.requireNonNull(environment, "environment");
        this.embeddingRuntime = Objects.requireNonNull(embeddingRuntime, "embeddingRuntime");
        this.cache = persistent
                ? new PersistentRagCacheManager(
                        environment, embeddingRuntime, cacheDirectory, cacheNamespace, searchExecutor, persistenceScheduler)
                : new DefaultRagCacheManager(environment, embeddingRuntime, searchExecutor);
        this.libraries = new RagLibraryRegistry(environment, persistent ? cacheDirectory : null);
    }

    public boolean embeddingAvailable() {
        return embeddingRuntime.available();
    }

    public RagCacheManager cache() {
        return cache;
    }

    public float[] embedQueryVector(String queryText) {
        try {
            return embeddingRuntime.embed(queryText);
        } catch (Exception ignored) {
            return null;
        }
    }

    public RagWriteResult upsert(String uid, String entryId, String content, float[] vector) {
        String validationError = RagEntryLimits.validationError(entryId, content, true);
        if (validationError != null) {
            return RagWriteResult.failure(validationError);
        }
        if (requiresEmbedding(content, vector) && !embeddingAvailable()) {
            return RagWriteResult.failure("EMBEDDING_NOT_READY");
        }
        cache.upsert(uid, entryId, content, vector);
        return cache.hasEntry(uid, entryId) ? RagWriteResult.ok() : RagWriteResult.failure("RAG_WRITE_FAILED");
    }

    public RagWriteResult patch(
            String uid,
            String entryId,
            String content,
            float[] vector,
            boolean updateContent,
            boolean updateVector
    ) {
        String validationError = RagEntryLimits.validationError(entryId, content, updateContent);
        if (validationError != null) {
            return RagWriteResult.failure(validationError);
        }
        if (updateVector && requiresEmbedding(content, vector) && !embeddingAvailable()) {
            return RagWriteResult.failure("EMBEDDING_NOT_READY");
        }
        cache.patch(uid, entryId, content, vector, updateContent, updateVector);
        return cache.hasEntry(uid, entryId) ? RagWriteResult.ok() : RagWriteResult.failure("RAG_WRITE_FAILED");
    }

    public boolean delete(String uid, String entryId) {
        cache.deleteEntry(uid, entryId);
        return !cache.hasEntry(uid, entryId);
    }

    public boolean clear(String uid) {
        cache.clearUid(uid);
        return !cache.hasCache(uid);
    }

    public boolean hasEntry(String uid, String entryId) {
        return cache.hasEntry(uid, entryId);
    }

    public boolean hasCache(String uid) {
        return cache.hasCache(uid);
    }

    public List<RagCacheManager.RagEntrySearchResult> searchEntries(String uid, String queryText, int topK, float threshold) {
        return cache.searchEntries(uid, queryText, topK, threshold);
    }

    /**
     * Lexical search over request-supplied contents: nothing is stored or registered, so this is
     * free of side effects. Vector search is deliberately not attempted here — inline candidates
     * have no stored vectors.
     */
    public List<RagCacheManager.RagEntrySearchResult> searchInline(
            List<String> contents,
            String queryText,
            int topK,
            float threshold
    ) {
        if (contents == null || contents.isEmpty() || queryText == null || queryText.isBlank()) {
            return List.of();
        }
        VectorStore store = new VectorStore("inline");
        int index = 0;
        for (String content : contents) {
            if (content != null && !content.isBlank()) {
                store.upsert(Integer.toString(index), content, null);
            }
            index++;
        }
        return store.searchEntries(null, store.bm25Scores(queryText), topK, threshold);
    }

    public RagLibraryRegistry.RagLibraryMeta registerLibrary(String uid, String modid, String visibility, List<String> tags) {
        libraries.register(uid, modid, visibility, tags);
        return libraries.meta(uid);
    }

    public void unregisterLibrary(String uid) {
        libraries.unregister(uid);
    }

    public RagLibraryRegistry.RagLibraryMeta library(String uid) {
        return libraries.meta(uid);
    }

    public List<RagLibraryRegistry.RagLibraryMeta> sharedByModid(String modid) {
        return libraries.sharedByModid(modid);
    }

    public List<RagLibraryRegistry.RagLibraryMeta> sharedByTags(List<String> tags) {
        return libraries.sharedByTags(tags);
    }

    public List<LibrarySearchResult> searchSharedByModid(String modid, String queryText, int topK, float threshold) {
        return searchLibraries(libraries.sharedByModid(modid), queryText, topK, threshold);
    }

    public List<LibrarySearchResult> searchSharedByTags(List<String> tags, String queryText, int topK, float threshold) {
        return searchLibraries(libraries.sharedByTags(tags), queryText, topK, threshold);
    }

    public void shutdown() {
        cache.flush();
    }

    private List<LibrarySearchResult> searchLibraries(
            List<RagLibraryRegistry.RagLibraryMeta> candidates,
            String queryText,
            int topK,
            float threshold
    ) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        List<LibrarySearchResult> results = new ArrayList<>();
        // One query vector for the whole shared search. Computing it inside the loop made a lookup over
        // six libraries pay six embeddings for the same text (measured: 3 libraries, 3 embeddings).
        float[] queryVector = embeddingAvailable() ? embedQueryVector(queryText) : null;
        for (RagLibraryRegistry.RagLibraryMeta library : candidates) {
            List<RagCacheManager.RagEntrySearchResult> entries = queryVector == null
                    ? searchEntries(library.uid(), queryText, topK, threshold)
                    : cache.searchEntries(library.uid(), queryText, queryVector, topK, threshold);
            if (!entries.isEmpty()) {
                results.add(new LibrarySearchResult(library.uid(), library, entries));
            }
        }
        return List.copyOf(results);
    }

    private boolean requiresEmbedding(String content, float[] vector) {
        return !hasUsableVector(vector) && content != null && !content.isBlank();
    }

    private static boolean hasUsableVector(float[] vector) {
        if (vector == null || vector.length == 0) {
            return false;
        }
        for (float value : vector) {
            if (Float.isNaN(value) || Float.isInfinite(value)) {
                return false;
            }
        }
        return true;
    }

    public record RagWriteResult(boolean success, String errorCode) {
        public RagWriteResult {
            errorCode = errorCode == null ? "" : errorCode.trim();
        }

        static RagWriteResult ok() {
            return new RagWriteResult(true, "");
        }

        static RagWriteResult failure(String errorCode) {
            return new RagWriteResult(false, errorCode);
        }
    }

    public record LibrarySearchResult(
            String uid,
            RagLibraryRegistry.RagLibraryMeta library,
            List<RagCacheManager.RagEntrySearchResult> entries
    ) {
        public LibrarySearchResult {
            uid = uid == null ? "" : uid.trim();
            entries = entries == null ? List.of() : List.copyOf(entries);
        }
    }
}
