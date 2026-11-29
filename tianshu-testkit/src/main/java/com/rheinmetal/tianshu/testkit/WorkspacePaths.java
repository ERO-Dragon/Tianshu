package com.rheinmetal.tianshu.testkit;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** Resolves source paths in the split workspace (adapter + ferry + one worktree per feature module). */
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

    public static List<Path> roots() {
        LinkedHashSet<Path> roots = new LinkedHashSet<>();
        roots.add(workspaceRoot());
        addIfSet(roots, "tianshu.ferryRoot");
        roots.addAll(featureRoots().values());
        return List.copyOf(roots);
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

    /**
     * The directory that owns the product documentation. Documentation is maintained once, in the entry
     * worktree, so a linked worktree resolves it across the shared {@code .git} instead of keeping a copy.
     */
    public static Path docRoot() {
        return docRoot(workspaceRoot(), System.getProperty("tianshu.docRoot"));
    }

    /** Resolves the documentation root for an explicit worktree root; {@code configured} overrides everything. */
    public static Path docRoot(Path worktreeRoot, String configured) {
        if (configured != null && !configured.isBlank()) {
            Path configuredRoot = Path.of(configured).toAbsolutePath().normalize();
            if (Files.isDirectory(configuredRoot)) {
                return configuredRoot;
            }
        }
        Path local = worktreeRoot.resolve("doc");
        if (Files.isDirectory(local)) {
            return local;
        }
        return mainWorktreeRoot(worktreeRoot)
                .map(root -> root.resolve("doc"))
                .filter(Files::isDirectory)
                .orElseThrow(() -> new IllegalStateException(
                        "no doc/ in " + worktreeRoot + " or its main worktree; set -Dtianshu.docRoot"));
    }

    /** One documentation file, resolved relative to {@link #docRoot()}. */
    public static Path doc(String relative) {
        Path root = docRoot();
        Path file = root.resolve(relative).normalize();
        if (!Files.isRegularFile(file)) {
            throw new IllegalStateException("cannot find doc/" + relative + " under " + root);
        }
        return file;
    }

    /**
     * The main worktree owning this checkout's git directory, when this checkout is a linked worktree.
     * A main worktree has a {@code .git} directory; a linked one has a {@code .git} file pointing at
     * {@code <main>/.git/worktrees/<name>}.
     */
    static Optional<Path> mainWorktreeRoot(Path worktreeRoot) {
        Path dotGit = worktreeRoot.resolve(".git");
        if (!Files.isRegularFile(dotGit)) {
            return Optional.empty();
        }
        String pointer;
        try {
            pointer = Files.readString(dotGit, StandardCharsets.UTF_8).trim();
        } catch (IOException failure) {
            return Optional.empty();
        }
        String prefix = "gitdir:";
        if (!pointer.startsWith(prefix)) {
            return Optional.empty();
        }
        Path gitDir = Path.of(pointer.substring(prefix.length()).trim()).toAbsolutePath().normalize();
        Path worktrees = gitDir.getParent();
        if (worktrees == null || !hasFileName(worktrees, "worktrees")) {
            return Optional.empty();
        }
        Path owner = worktrees.getParent();
        if (owner == null || !hasFileName(owner, ".git")) {
            return Optional.empty();
        }
        return Optional.ofNullable(owner.getParent());
    }

    private static boolean hasFileName(Path path, String name) {
        return path.getFileName() != null && path.getFileName().toString().equals(name);
    }

    private static void addIfSet(LinkedHashSet<Path> roots, String property) {
        String configured = System.getProperty(property);
        if (configured != null && !configured.isBlank()) {
            roots.add(Path.of(configured).toAbsolutePath().normalize());
        }
    }
}