package com.rheinmetal.tianshu.testkit;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Resolves paths in the split workspace: the adapter, the ferry slice and one worktree per feature module.
 *
 * <p>Sources, resources and documentation are addressed the same way — {@code tianshu-echo/src/...} for a
 * module's sources and {@code tianshu-echo/doc/...} for its docs, {@code tianshu-core/...} for the ferry
 * modules, {@code tianshu-adapter/...} for the version adapters. Each slice keeps its own {@code doc/} next
 * to the code it describes, so there is no single documentation root to resolve.</p>
 */
public final class WorkspacePaths {

    /**
     * Maps a feature module's Gradle name to the root of the worktree that carries it.
     *
     * <p>Every feature module owns its branch and its working tree, so there is no features directory to walk
     * up to any more. The adapter build passes the map as {@code <module>=<root>} pairs joined by the platform
     * path separator; a path such as {@code tianshu-echo/src/main/java/...} keeps its readable,
     * repository-relative form and is resolved against the root named by its first segment.</p>
     */
    private static final String FEATURE_ROOTS_PROPERTY = "tianshu.featureRoots";

    private WorkspacePaths() {
    }

    public static Path workspaceRoot() {
        return LangShards.repositoryRoot();
    }

    /**
     * The feature module worktrees, keyed by Gradle module name, in the order the build lists them.
     *
     * <p>Empty when the property is absent — a bare {@code ferry} checkout has no feature worktrees next to it,
     * and callers that need one get a clear failure instead of a path that happens to resolve.</p>
     */
    public static Map<String, Path> featureRoots() {
        String configured = System.getProperty(FEATURE_ROOTS_PROPERTY);
        if (configured == null || configured.isBlank()) {
            return Map.of();
        }
        Map<String, Path> roots = new LinkedHashMap<>();
        for (String entry : configured.split(Pattern.quote(File.pathSeparator))) {
            if (entry.isBlank()) {
                continue;
            }
            int separator = entry.indexOf('=');
            if (separator <= 0 || separator == entry.length() - 1) {
                throw new IllegalArgumentException(
                        "expected <module>=<worktree root> in -D" + FEATURE_ROOTS_PROPERTY + ": " + entry);
            }
            roots.put(entry.substring(0, separator).trim(),
                    Path.of(entry.substring(separator + 1).trim()).toAbsolutePath().normalize());
        }
        return Collections.unmodifiableMap(roots);
    }

    /**
     * The distinct trees to search, widest first.
     *
     * <p>A root that sits inside an earlier one is dropped: a feature worktree opened on its own has the slice
     * root as {@code workspaceRoot} and its module directory as a feature root, and searching both would find
     * every file twice — which the language tests report as a duplicate key in the same shard.</p>
     */
    public static List<Path> roots() {
        LinkedHashSet<Path> roots = new LinkedHashSet<>();
        roots.add(workspaceRoot());
        addIfSet(roots, "tianshu.ferryRoot");
        roots.addAll(featureRoots().values());
        List<Path> distinct = new ArrayList<>();
        for (Path root : roots) {
            Path normalized = root.toAbsolutePath().normalize();
            if (distinct.stream().noneMatch(existing -> normalized.startsWith(existing))) {
                distinct.add(normalized);
            }
        }
        return List.copyOf(distinct);
    }

    /**
     * Resolves a repository-relative path, which may name a feature module's worktree by its Gradle name.
     *
     * <p>{@code tianshu-echo/src/...} is resolved against the {@code tianshu-echo} worktree, and everything else
     * against the slice roots ({@code tianshu-core/src/...} against {@code ferryRoot}, {@code tianshu-adapter/...}
     * against the adapter worktree). Both separators are accepted, because callers pass either a literal or a
     * {@link Path} built on the current platform.</p>
     */
    public static Optional<Path> find(String relative) {
        String normalized = relative.replace('\\', '/');
        for (Map.Entry<String, Path> root : featureRoots().entrySet()) {
            Path candidate = resolveInFeatureRoot(root, normalized);
            if (candidate != null && Files.exists(candidate)) {
                return Optional.of(candidate);
            }
        }
        for (Path root : roots()) {
            Path candidate = root.resolve(relative).normalize();
            if (Files.exists(candidate)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    public static Path require(String relative) {
        return find(relative).orElseThrow(() -> new IllegalStateException(
                "cannot find " + relative + " under " + roots() + " or " + featureRoots().keySet()));
    }

    /**
     * The repository-relative form of a path, with a feature module's worktree prefixed by its Gradle name.
     *
     * <p>This is what keeps an expected path such as {@code tianshu-echo/src/main/resources/...} readable after
     * the module moved into a worktree of its own: the worktree root alone would relativize to {@code src/...},
     * which names nothing outside that one module.</p>
     */
    public static String logical(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        for (Map.Entry<String, Path> root : featureRoots().entrySet()) {
            if (absolute.startsWith(root.getValue())) {
                return root.getKey() + "/" + root.getValue().relativize(absolute).toString().replace('\\', '/');
            }
        }
        for (Path root : roots()) {
            Path normalizedRoot = root.toAbsolutePath().normalize();
            if (absolute.startsWith(normalizedRoot)) {
                return normalizedRoot.relativize(absolute).toString().replace('\\', '/');
            }
        }
        return absolute.toString().replace('\\', '/');
    }

    private static Path resolveInFeatureRoot(Map.Entry<String, Path> root, String normalized) {
        String name = root.getKey();
        if (normalized.equals(name)) {
            return root.getValue();
        }
        String prefix = name + "/";
        if (!normalized.startsWith(prefix)) {
            return null;
        }
        return root.getValue().resolve(normalized.substring(prefix.length())).normalize();
    }

    private static void addIfSet(LinkedHashSet<Path> roots, String property) {
        String configured = System.getProperty(property);
        if (configured != null && !configured.isBlank()) {
            roots.add(Path.of(configured).toAbsolutePath().normalize());
        }
    }
}
