package com.rheinmetal.tianshu.lab.acceptance;

import java.util.Locale;

/**
 * Run context for an acceptance pass: which suite was asked for, and which adapter is answering.
 *
 * <p>The bench is compiled once per adapter version, so the game version and loader cannot be
 * imported directly here: a direct {@code SharedConstants} or Fabric call would stop the module
 * from compiling on the other loaders. Both are read reflectively instead, and an unknown answer
 * stays "unknown" rather than being guessed. The report keeps the three values beside the cases so
 * two runs from different branches stay distinguishable after the file is copied elsewhere.</p>
 *
 * <p>Selection is deliberately environment-first: every adapter branch already forwards its own
 * {@code -P...} flags, and a branch that predates this feature has no flag to forward. An
 * environment variable works on all of them without editing nineteen build files; the system
 * property stays available for a launcher that prefers it.</p>
 */
public final class AcceptanceContext {

    public static final String SUITE_ALL = "all";
    public static final String SUITE_WEAVING = "weaving";
    public static final String SUITE_WEAVING_FULL = "weaving-full";
    public static final String SUITE_ECHO = "echo";

    /**
     * Echo's platform-facing rows, run on every adapter branch.
     *
     * <p>Echo's whole suite is platform-facing: the module contract, lifecycle, service table, produced
     * topics and one round trip per public entry point. What is pure Java (session arbitration, text
     * normalisation, the backends) stays in the module's own JUnit suite rather than being replayed here.</p>
     */
    private static final String ECHO_PREFIX = "E-";

    /**
     * Platform-facing rows for a cross-version pass: the module contract, lifecycle, settings
     * plumbing, status, and one blocking plus one streaming call to prove the wiring.
     *
     * <p>Protocol details, RAG ranking, sessions and the reasoning ladder are pure Java and are
     * exercised once on the baseline; repeating them on every adapter branch would cost hours and
     * say nothing about the platform. The full list stays available as {@code weaving-full}.</p>
     */
    private static final java.util.Set<String> WEAVING_PLATFORM = java.util.Set.of(
            "W-ENV-01", "W-ENV-02", "W-ENV-03",
            "W-SVC-01", "W-SVC-04", "W-SVC-05", "W-SVC-06",
            "W-PRI-05", "W-REQ-01", "W-REQ-02",
            "W-LIFE-01", "W-LIFE-02", "W-LIFE-03", "W-LIFE-04",
            "W-LIFE-05", "W-LIFE-06", "W-LIFE-07", "W-LIFE-08");

    private static final String SUITE_PROPERTY = "tianshu.lab.acceptance.suite";
    private static final String SUITE_ENVIRONMENT = "TIANSHU_LAB_SUITE";
    private static final String EXIT_ENVIRONMENT = "TIANSHU_LAB_EXIT";

    private static volatile String runtimeSuite;

    private AcceptanceContext() {
    }

    /** The suite picked in the in-game console; {@code null} falls back to the launcher selection. */
    public static void select(String suite) {
        if (suite == null || suite.isBlank() || SUITE_ALL.equalsIgnoreCase(suite.trim())) {
            runtimeSuite = null;
            return;
        }
        String value = suite.trim().toLowerCase(Locale.ROOT);
        runtimeSuite = SUITE_WEAVING_FULL.equals(value) || SUITE_WEAVING.equals(value) || SUITE_ECHO.equals(value)
                ? value : null;
    }

    /** {@code all} unless the console or the launcher asked for a narrower suite. */
    public static String suite() {
        String selected = runtimeSuite;
        if (selected != null) {
            return selected;
        }
        String value = firstNonBlank(System.getProperty(SUITE_PROPERTY), System.getenv(SUITE_ENVIRONMENT));
        return value == null ? SUITE_ALL : value.toLowerCase(Locale.ROOT);
    }

    /** Whether the requested suite contains this case id. */
    public static boolean includes(String suite, String caseId) {
        if (suite == null || suite.isBlank() || SUITE_ALL.equalsIgnoreCase(suite.trim())) {
            return true;
        }
        if (SUITE_WEAVING.equalsIgnoreCase(suite.trim())) {
            return AcceptanceReport.SELF_CHECK_ID.equals(caseId) || WEAVING_PLATFORM.contains(caseId);
        }
        if (SUITE_WEAVING_FULL.equalsIgnoreCase(suite.trim())) {
            return AcceptanceReport.SELF_CHECK_ID.equals(caseId)
                    || (caseId != null && caseId.startsWith("W-"));
        }
        if (SUITE_ECHO.equalsIgnoreCase(suite.trim())) {
            return AcceptanceReport.SELF_CHECK_ID.equals(caseId)
                    || (caseId != null && caseId.startsWith(ECHO_PREFIX));
        }
        return true;
    }

    public static boolean weavingOnly() {
        return SUITE_WEAVING.equals(suite());
    }

    /** Either weaving tier; both always keep the self-check. */
    public static boolean weavingSuite() {
        return SUITE_WEAVING.equals(suite()) || SUITE_WEAVING_FULL.equals(suite());
    }

    /** The echo platform tier; it also keeps the self-check. */
    public static boolean echoSuite() {
        return SUITE_ECHO.equals(suite());
    }

    /** Whether the launcher wants the process to end with the verdict as its exit code. */
    public static boolean exitWhenDone() {
        String value = firstNonBlank(System.getProperty("tianshu.lab.acceptance.exit"),
                System.getenv(EXIT_ENVIRONMENT));
        return value != null && ("1".equals(value) || "true".equalsIgnoreCase(value));
    }

    /** Minecraft version of the running game, or {@code unknown} when this branch has no answer. */
    public static String minecraftVersion() {
        try {
            Class<?> shared = Class.forName("net.minecraft.SharedConstants");
            Object version = shared.getMethod("getCurrentVersion").invoke(null);
            Object name = version.getClass().getMethod("getName").invoke(version);
            if (name instanceof String text && !text.isBlank()) {
                return text;
            }
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            // Older or differently mapped branches keep the fallback below.
        }
        String fallback = firstNonBlank(System.getProperty("tianshu.lab.minecraft.version"),
                System.getenv("TIANSHU_LAB_MC"));
        return fallback == null ? "unknown" : fallback;
    }

    /** Loader family of the running adapter, detected by the loader class that is actually present. */
    public static String loader() {
        if (present("net.fabricmc.loader.api.FabricLoader")) {
            return "fabric";
        }
        if (present("net.neoforged.fml.loading.FMLEnvironment")) {
            return "neoforge";
        }
        if (present("net.minecraftforge.fml.loading.FMLEnvironment")) {
            return "forge";
        }
        String fallback = firstNonBlank(System.getProperty("tianshu.lab.loader"),
                System.getenv("TIANSHU_LAB_LOADER"));
        return fallback == null ? "unknown" : fallback;
    }

    /** A file-name-safe run label such as {@code 1.21.1-fabric-weaving}. */
    public static String label() {
        return safe(minecraftVersion()) + "-" + safe(loader()) + "-" + safe(suite());
    }

    private static boolean present(String className) {
        try {
            Class.forName(className, false, AcceptanceContext.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError absent) {
            return false;
        }
    }

    private static String safe(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        return value.trim().replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first.trim();
        }
        return second == null || second.isBlank() ? null : second.trim();
    }
}