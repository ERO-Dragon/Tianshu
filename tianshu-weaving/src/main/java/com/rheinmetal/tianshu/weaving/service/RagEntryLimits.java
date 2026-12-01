package com.rheinmetal.tianshu.weaving.service;

import java.nio.charset.StandardCharsets;

/** Limits shared by RAG writes and the persistent cache reader. */
final class RagEntryLimits {
    static final int MAX_TEXT_BYTES = 1_048_576;
    static final int MAX_ENTRY_ID_BYTES = 4_096;
    static final int MAX_VECTOR_DIMENSION = 65_536;

    private RagEntryLimits() {
    }

    static String validationError(String entryId, String content, boolean contentUpdated) {
        String normalizedId = entryId == null ? "" : entryId.trim();
        if (normalizedId.isEmpty()) {
            return "RAG_ENTRY_ID_INVALID";
        }
        if (utf8Length(normalizedId) > MAX_ENTRY_ID_BYTES) {
            return "RAG_ENTRY_ID_TOO_LARGE";
        }
        String normalizedContent = content == null ? "" : content.trim();
        if (contentUpdated && utf8Length(normalizedContent) > MAX_TEXT_BYTES) {
            return "RAG_ENTRY_CONTENT_TOO_LARGE";
        }
        return null;
    }

    private static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }
}
