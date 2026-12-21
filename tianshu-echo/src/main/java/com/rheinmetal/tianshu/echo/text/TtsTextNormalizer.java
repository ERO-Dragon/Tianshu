package com.rheinmetal.tianshu.echo.text;

import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Makes synthesizer input pronounceable. It acts only on the text that goes into speech synthesis: stored
 * history and the chat UI keep the original characters.
 *
 * <p>Why this exists: what the player hears is what the model wrote, and the speech path carries no layout
 * semantics. Markdown emphasis marks, list bullets, emoji, URLs and brackets are all read out character by
 * character; item ids ({@code minecraft:anvil}) and coordinates ({@code 120,64,-300}) additionally make the
 * engine insert unnatural pauses on {@code :} and {@code ,}. The prompt can only lower their probability, so
 * this class is the deterministic backstop.</p>
 *
 * <p>Contract:</p>
 * <ul>
 *   <li><b>Pure</b>: no state, no logging, no clock. The same input always yields the same output
 *       ({@link #normalize} and {@link #normalizeWithReport});</li>
 *   <li><b>Idempotent</b>: {@code normalize(normalize(x)) == normalize(x)}, and already clean text is returned
 *       untouched;</li>
 *   <li><b>Word-free</b>: every substitution either deletes characters or turns them into punctuation (URLs are
 *       dropped, never read as "link"), so this class carries no localized text and needs no resource key.</li>
 *   <li><b>Script-aware</b>: characters of a writing system the loaded model has no phonemes for are removed
 *       instead of being tokenised into noise — see {@link #normalizeWithReport(String, ScriptCoverage)} and
 *       {@link ScriptCoverage#fromSupportedScripts(java.util.Collection)};</li>
 * </ul>
 *
 * <p>The only degradation that is counted: an item id whose namespace-stripped body has nothing readable (for
 * example {@code a:__}). The fragment is kept verbatim and reported through
 * {@link Result#unresolvedIdentifiers()}; whether that deserves a diagnostic is the caller's decision.</p>
 */
public final class TtsTextNormalizer {

    /**
     * A writing system a model may or may not be able to say.
     *
     * <p>One row owns the writing-system pattern and any punctuation that travels with it. The model catalog
     * declares which of these identifiers a model supports. Filtering, counting and per-stream reporting all
     * use this enum, so a writing system has one implementation and each model has one explicit declaration.</p>
     */
    public enum Script {
        /** Latin letters, including accented and full-width forms. */
        LATIN("\\p{IsLatin}+", null),
        /** Han characters, with the CJK punctuation that carries their intonation. */
        HAN("\\p{IsHan}+", CJK_PUNCTUATION),
        HIRAGANA("\\p{IsHiragana}+", null),
        KATAKANA("\\p{IsKatakana}+", null),
        HANGUL("\\p{IsHangul}+", null),
        CYRILLIC("\\p{IsCyrillic}+", null),
        GREEK("\\p{IsGreek}+", null),
        ARABIC("\\p{IsArabic}+", null),
        HEBREW("\\p{IsHebrew}+", null),
        THAI("\\p{IsThai}+", null),
        DEVANAGARI("\\p{IsDevanagari}+", null);

        private final Pattern pattern;
        private final Pattern companion;

        Script(String regex, String companionRegex) {
            this.pattern = Pattern.compile(regex);
            this.companion = companionRegex == null ? null : Pattern.compile(companionRegex);
        }

        /** The diagnostic attribute name, e.g. {@code removedLatin}. */
        public String attributeName() {
            return "removed" + name().charAt(0) + name().substring(1).toLowerCase(Locale.ROOT);
        }
    }

    /**
     * Which scripts one model can actually say, from its explicit catalog declaration.
     *
     * <p>An empty coverage means "unknown", and unknown keeps the text: deleting characters from a model that
     * could have said them is worse than the one model that cannot. The values are {@link Script} identifiers,
     * independent of the model's human-language labels.</p>
     */
    public record ScriptCoverage(Set<Script> speakable) {

        public static final ScriptCoverage UNKNOWN = new ScriptCoverage(Set.of());

        public ScriptCoverage {
            speakable = speakable == null ? Set.of() : Set.copyOf(speakable);
        }

        public static ScriptCoverage fromSupportedScripts(Collection<String> supportedScripts) {
            if (supportedScripts == null || supportedScripts.isEmpty()) {
                return UNKNOWN;
            }
            Set<Script> scripts = EnumSet.noneOf(Script.class);
            for (String identifier : supportedScripts) {
                if (identifier == null || identifier.isBlank()) {
                    continue;
                }
                try {
                    scripts.add(Script.valueOf(identifier.trim().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException unknownScript) {
                    // A typo or a catalog entry newer than this runtime must not make us guess what to delete.
                    return UNKNOWN;
                }
            }
            return scripts.isEmpty() ? UNKNOWN : new ScriptCoverage(scripts);
        }

        /** Unset coverage says yes: only a model that declared some scripts can be judged against them. */
        public boolean canSpeak(Script script) {
            return speakable.isEmpty() || speakable.contains(script);
        }
    }

    /**
     * Outcome of one pass: the text to speak, the number of ids that could not be made readable, and how many
     * characters were dropped per writing system the model cannot say.
     *
     * <p>The counts are what let the caller tell "the caller sent nothing" apart from "this model cannot say
     * what the caller sent" — both end up blank, and only one of them is the caller's mistake.</p>
     */
    public record Result(String text, int unresolvedIdentifiers, Map<Script, Integer> removedCharacters) {

        public Result {
            text = text == null ? "" : text;
            unresolvedIdentifiers = Math.max(0, unresolvedIdentifiers);
            removedCharacters = removedCharacters == null ? Map.of() : Map.copyOf(removedCharacters);
        }

        /** A pass that dropped no characters, for the paths that do not filter by script. */
        public Result(String text, int unresolvedIdentifiers) {
            this(text, unresolvedIdentifiers, Map.of());
        }

        public int removedCharacters(Script script) {
            return removedCharacters.getOrDefault(script, 0);
        }

        public int totalRemovedCharacters() {
            return removedCharacters.values().stream().mapToInt(Integer::intValue).sum();
        }
    }

    // Reasoning traces must never reach speech.
    private static final Pattern THINK_BLOCK =
            Pattern.compile("(?is)<(?:think|reasoning|reflection)[^>]*>.*?</(?:think|reasoning|reflection)>");
    private static final Pattern THINK_SELF_CLOSING =
            Pattern.compile("(?i)<(?:think|reasoning|reflection)[^>]*/>");

    // Code: whole fence lines go away, inline backticks lose only their marks so the content survives.
    private static final Pattern CODE_FENCE = Pattern.compile("(?m)^\\s*(?:```|~~~).*$");
    private static final Pattern INLINE_CODE = Pattern.compile("`+");

    // Markdown structure marks.
    private static final Pattern MD_LINK = Pattern.compile("\\[([^\\]]*)\\]\\([^)]*\\)");
    private static final Pattern MD_HEADING = Pattern.compile("(?m)^\\s{0,3}#{1,6}\\s+");
    private static final Pattern MD_QUOTE = Pattern.compile("(?m)^\\s*>\\s?");
    private static final Pattern MD_LIST_MARKER =
            Pattern.compile("(?m)^\\s*(?:[-*+•·▪◦]|\\d{1,2}[.)])\\s+");
    private static final Pattern MD_EMPHASIS_STRONG = Pattern.compile("\\*\\*([^*]+)\\*\\*");
    private static final Pattern MD_EMPHASIS_UNDERSCORE = Pattern.compile("__([^_]+)__");
    private static final Pattern MD_EMPHASIS_SINGLE = Pattern.compile("\\*([^*]+)\\*");
    private static final Pattern MD_TABLE_PIPE = Pattern.compile("\\|");

    // URLs and emoji: nothing about them is worth speaking, so they are dropped.
    private static final Pattern URL = Pattern.compile("(?i)\\b(?:https?://|www\\.)\\S+");
    private static final Pattern EMOJI = Pattern.compile(
            "[\\x{1F000}-\\x{1FAFF}\\x{1F1E6}-\\x{1F1FF}\\x{2190}-\\x{21FF}\\x{2300}-\\x{23FF}"
                    + "\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{FE0E}\\x{FE0F}\\x{200D}\\x{20E3}]");

    /**
     * CJK punctuation: a mark that belongs to a writing system the model cannot say carries its intonation, and
     * an English model receives it as an unknown token. It travels with {@link Script#HAN} instead of being
     * counted on its own — the player asked about characters, not commas.
     */
    private static final String CJK_PUNCTUATION =
            "[\\x{3000}\\x{3001}\\x{3002}\\x{300A}-\\x{3011}\\x{3014}\\x{3015}\\x{FF01}\\x{FF08}\\x{FF09}"
                    + "\\x{FF0C}\\x{FF1A}\\x{FF1B}\\x{FF1F}]";

    // Item ids: minecraft:anvil -> anvil. The namespace carries no information for a listener.
    private static final Pattern IDENTIFIER =
            Pattern.compile("(?<![\\w.\\-])([a-z0-9_.\\-]+):([a-z0-9_./\\-]+)(?![\\w.\\-])");
    private static final Pattern IDENTIFIER_SEPARATOR = Pattern.compile("[_/]+");

    // Brackets: the marks go away, their content stays (a space keeps the words apart).
    private static final Pattern BRACKETS = Pattern.compile("[()\\[\\]（）【】]");

    // Repeated dashes and ellipses collapse to one copy of the mark the caller used.
    private static final Pattern ELLIPSIS = Pattern.compile("…+|\\.{3,}|。{2,}|·{3,}");
    private static final Pattern DASH = Pattern.compile("—+|―+|－{2,}|-{2,}");
    // A pause run is one boundary, but its punctuation still belongs to the text's writing convention.
    private static final Pattern PAUSE_RUN = Pattern.compile("[，,、；：]+");
    private static final Pattern LEADING_PAUSE = Pattern.compile("^[，,、；：]+");
    private static final Pattern TRAILING_PAUSE = Pattern.compile("[，,、；：\\-—]+$");

    // Commas inside numeric triples: dropping them removes the "120, pause, 64" artifact.
    private static final Pattern NUMBER_SEPARATOR = Pattern.compile("(?<=\\d),\\s?(?=\\s?-?\\d)");

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    /**
     * Cleans one piece of text that is about to be spoken.
     *
     * @param rawText model output; {@code null} or blank yields an empty string
     * @return speakable text (trimmed, runs of whitespace collapsed into one space)
     */
    public String normalize(String rawText) {
        return normalizeWithReport(rawText).text();
    }

    /**
     * Same as {@link #normalize}, but also reports how many item ids could not be made readable, so the caller
     * can record a diagnostic.
     */
    public Result normalizeWithReport(String rawText) {
        return normalizeWithReport(rawText, ScriptCoverage.UNKNOWN);
    }

    /**
     * Same as {@link #normalizeWithReport(String)}, with the model's declared script coverage as an input.
     *
     * <p>A model that does not declare {@link Script#LATIN} may lack phonemes for Latin letters, and one that
     * does not declare {@link Script#HAN} may lack phonemes for Han characters. Its tokenizer can turn those
     * characters into noise, so uncovered characters are removed. Text left with nothing to say becomes blank
     * so the caller can reject it with the real reason instead of speaking nonsense.</p>
     *
     * @param coverage {@link ScriptCoverage#fromSupportedScripts(Collection)} for the model that will speak this text
     */
    public Result normalizeWithReport(String rawText, ScriptCoverage coverage) {
        ScriptCoverage model = coverage == null ? ScriptCoverage.UNKNOWN : coverage;
        if (rawText == null || rawText.isBlank()) {
            return new Result("", 0);
        }
        String text = THINK_BLOCK.matcher(rawText).replaceAll("");
        text = THINK_SELF_CLOSING.matcher(text).replaceAll("");
        text = CODE_FENCE.matcher(text).replaceAll("");
        text = MD_LINK.matcher(text).replaceAll("$1");
        text = INLINE_CODE.matcher(text).replaceAll("");
        text = MD_HEADING.matcher(text).replaceAll("");
        text = MD_QUOTE.matcher(text).replaceAll("");
        text = MD_LIST_MARKER.matcher(text).replaceAll("");
        text = MD_EMPHASIS_STRONG.matcher(text).replaceAll("$1");
        text = MD_EMPHASIS_UNDERSCORE.matcher(text).replaceAll("$1");
        text = MD_EMPHASIS_SINGLE.matcher(text).replaceAll("$1");
        text = URL.matcher(text).replaceAll("");
        text = MD_TABLE_PIPE.matcher(text).replaceAll(" ");
        text = EMOJI.matcher(text).replaceAll("");

        IdentifierRewrite identifiers = rewriteIdentifiers(text);
        text = BRACKETS.matcher(identifiers.text()).replaceAll(" ");
        text = collapseRepeatedPunctuation(text, ELLIPSIS);
        text = collapseRepeatedPunctuation(text, DASH);
        text = NUMBER_SEPARATOR.matcher(text).replaceAll(" ");

        text = text.replace('\r', ' ').replace('\n', ' ');
        Map<Script, Integer> removed = new EnumMap<>(Script.class);
        for (Script script : Script.values()) {
            if (!model.canSpeak(script)) {
                text = drop(text, script, removed);
            }
        }
        text = WHITESPACE.matcher(text).replaceAll(" ");
        text = LEADING_PAUSE.matcher(text).replaceAll("");
        text = TRAILING_PAUSE.matcher(text).replaceAll("");
        text = collapseRepeatedPunctuation(text, PAUSE_RUN);
        String trimmed = text.trim();
        if (!trimmed.isEmpty() && trimmed.chars().noneMatch(Character::isLetterOrDigit)) {
            // Punctuation left behind by unsupported text is noise, not a pause. A filtered request with no
            // speakable characters must not reach synthesis as punctuation alone.
            trimmed = "";
        }
        return new Result(trimmed, identifiers.unresolved(), removed);
    }

    /** Collapses a punctuation run without translating it to a mark from another writing convention. */
    private static String collapseRepeatedPunctuation(String text, Pattern pattern) {
        Matcher matcher = pattern.matcher(text);
        StringBuilder collapsed = new StringBuilder(text.length());
        while (matcher.find()) {
            matcher.appendReplacement(collapsed, Matcher.quoteReplacement(matcher.group().substring(0, 1)));
        }
        matcher.appendTail(collapsed);
        return collapsed.toString();
    }

    /**
     * Replaces every run of one writing system with a space, counting the characters it took out.
     *
     * <p>For a model that cannot say the script this is the difference between noise and silence, and the count
     * is what lets the caller name the reason instead of reporting an empty request.</p>
     */
    private static String drop(String text, Script script, Map<Script, Integer> removed) {
        String result = text;
        Matcher matcher = script.pattern.matcher(text);
        int count = 0;
        while (matcher.find()) {
            count += matcher.group().length();
        }
        if (count > 0) {
            removed.merge(script, count, Integer::sum);
            result = script.pattern.matcher(text).replaceAll(" ");
        }
        if (script.companion != null) {
            result = script.companion.matcher(result).replaceAll(" ");
        }
        return result;
    }

    /** Drops the namespace of item ids; a body with nothing readable is kept verbatim and counted. */
    private static IdentifierRewrite rewriteIdentifiers(String text) {
        Matcher matcher = IDENTIFIER.matcher(text);
        StringBuilder out = new StringBuilder(text.length());
        int unresolved = 0;
        while (matcher.find()) {
            String readable = IDENTIFIER_SEPARATOR.matcher(matcher.group(2)).replaceAll(" ").trim();
            if (readable.isEmpty()) {
                unresolved++;
                matcher.appendReplacement(out, Matcher.quoteReplacement(matcher.group()));
            } else {
                matcher.appendReplacement(out, Matcher.quoteReplacement(readable));
            }
        }
        matcher.appendTail(out);
        return new IdentifierRewrite(out.toString(), unresolved);
    }

    private record IdentifierRewrite(String text, int unresolved) {
    }
}
