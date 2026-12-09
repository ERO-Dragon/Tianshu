package com.rheinmetal.tianshu.dubhe.dialogue.currentinput;

import com.rheinmetal.tianshu.dubhe.DubheRequest;

import java.util.ArrayList;
import java.util.List;

public final class DubheInputNormalizer {
    private static final int MAX_USER_TEXT_CHARS = 4000;
    private static final int MAX_DELIVERY_SNAPSHOT_CHARS = 8000;

    public DubheNormalizedInput normalize(DubheRequest request) {
        DubheRequest effectiveRequest = request == null ? new DubheRequest("DUBHE.request", "", "") : request;
        List<String> tags = new ArrayList<>();
        String userText = effectiveRequest.userText();
        userText = normalizeWhitespace(userText);
        String deliverySnapshot = normalizeWhitespace(effectiveRequest.deliverySnapshot());
        boolean truncated = false;
        if (userText.length() > MAX_USER_TEXT_CHARS) {
            userText = userText.substring(0, MAX_USER_TEXT_CHARS);
            truncated = true;
            tags.add("user_text_truncated");
        }
        if (deliverySnapshot.length() > MAX_DELIVERY_SNAPSHOT_CHARS) {
            deliverySnapshot = deliverySnapshot.substring(0, MAX_DELIVERY_SNAPSHOT_CHARS);
            truncated = true;
            tags.add("delivery_snapshot_truncated");
        }
        return new DubheNormalizedInput(effectiveRequest.requestKey(), userText, deliverySnapshot, effectiveRequest.source(), userText.isBlank(), truncated, tags);
    }

    private String normalizeWhitespace(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return value.trim().replaceAll("[\\t\\x0B\\f\\r]+", " ").replaceAll("\\n{3,}", "\n\n");
    }
}
