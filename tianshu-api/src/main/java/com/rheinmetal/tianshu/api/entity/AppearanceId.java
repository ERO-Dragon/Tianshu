package com.rheinmetal.tianshu.api.entity;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The id a content mod gives one appearance: {@code namespace:path}.
 *
 * <p>An appearance is a number, nothing more. The adapter syncs "this body is bound to this id" to everyone that can
 * see the body; whichever mod declared the id decides what to draw — model format, textures, bones and animation are
 * all its business, and this project neither ships a format nor reads the resources. That is why a new kind of model
 * costs the content mod a renderer and costs us no adapter work.</p>
 *
 * <p>Binding is per body, so two carriers of the same kind can look different. A body with no binding, or bound to an
 * id whose provider is absent, keeps its default look (see {@code doc/功能/实体.md} §10).</p>
 */
public record AppearanceId(String namespace, String path) {

    private static final Pattern SEGMENT = Pattern.compile("[a-z0-9_.-]+");
    private static final int MAX_SEGMENT = 64;

    public AppearanceId {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(path, "path");
        requireSegment(namespace, "namespace");
        requireSegment(path, "path");
    }

    /** Parses {@code namespace:path}; a missing namespace is empty rather than "minecraft". */
    public static java.util.Optional<AppearanceId> parse(String text) {
        if (text == null) {
            return java.util.Optional.empty();
        }
        String trimmed = text.trim();
        int colon = trimmed.indexOf(':');
        if (colon <= 0 || colon == trimmed.length() - 1 || trimmed.indexOf(':', colon + 1) >= 0) {
            return java.util.Optional.empty();
        }
        try {
            return java.util.Optional.of(new AppearanceId(trimmed.substring(0, colon), trimmed.substring(colon + 1)));
        } catch (IllegalArgumentException malformed) {
            return java.util.Optional.empty();
        }
    }

    private static void requireSegment(String value, String field) {
        if (value.length() > MAX_SEGMENT || !SEGMENT.matcher(value).matches()) {
            throw new IllegalArgumentException(field + " must match " + SEGMENT.pattern() + " and be at most "
                    + MAX_SEGMENT + " characters: " + value);
        }
    }

    @Override
    public String toString() {
        return namespace + ":" + path;
    }
}