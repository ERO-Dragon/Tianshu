package com.rheinmetal.tianshu.echo.text;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TTS 可朗读性清洗：<b>只删字符或换成标点，不插词</b>。
 *
 * <p>这里的每条用例都对应"引擎会怎么念"：符号当字念、冒号与逗号加停顿。两类约束被钉死：
 * ① 对本来干净的文本<b>零改动</b>；② 对所有输入<b>幂等</b>（跑两遍等于跑一遍）。</p>
 */
class TtsTextNormalizerTest {

    private final TtsTextNormalizer normalizer = new TtsTextNormalizer();

    @Test
    void cleanTextIsReturnedUnchanged() {
        String clean = "你背包里大概有三组铁锭，够修两把镐。铁砧可以把它们修好。";

        assertEquals(clean, normalizer.normalize(clean), "干净文本必须零改动");
        assertEquals(0, normalizer.normalizeWithReport(clean).unresolvedIdentifiers());
    }

    @Test
    void markdownEmphasisIsRemoved() {
        assertEquals("铁砧 可以修复 工具", normalizer.normalize("**铁砧** 可以修复 __工具__"));
        assertEquals("斜体 也算", normalizer.normalize("*斜体* 也算"));
    }

    @Test
    void headingsQuotesAndListMarkersAreRemoved() {
        assertEquals("先挖矿 再造工作台", normalizer.normalize("- 先挖矿\n- 再造工作台"));
        assertEquals("第一步", normalizer.normalize("1. 第一步"));
        assertEquals("标题 正文", normalizer.normalize("## 标题\n正文"));
        assertEquals("引用的话", normalizer.normalize("> 引用的话"));
    }

    @Test
    void codeFencesAndBackticksAreRemovedButTheirContentStays() {
        assertEquals("铁砧 可以修", normalizer.normalize("```\n铁砧\n```\n可以修"));
        assertEquals("用 anvil 修", normalizer.normalize("用 `anvil` 修"));
    }

    @Test
    void emojiIsRemoved() {
        assertEquals("好的 我去看看", normalizer.normalize("好的 😀 我去看看 ✅"));
    }

    @Test
    void urlIsRemovedInsteadOfBeingReadOut() {
        assertEquals("看这里 就懂了", normalizer.normalize("看这里 https://example.com/a?b=1 就懂了"));
        assertEquals("去这个站", normalizer.normalize("去这个站 www.example.com"));
    }

    @Test
    void markdownLinkKeepsItsVisibleText() {
        assertEquals("铁砧 很实用", normalizer.normalize("[铁砧](https://wiki.example/anvil) 很实用"));
    }

    @Test
    void tablePipesAreRemoved() {
        assertEquals("铁砧 工具", normalizer.normalize("| 铁砧 | 工具 |"));
    }

    @Test
    void itemIdLosesItsNamespaceAndSeparators() {
        assertEquals("用 anvil 修", normalizer.normalize("用 minecraft:anvil 修"));
        assertEquals("拿 diamond sword", normalizer.normalize("拿 minecraft:diamond_sword"));
    }

    @Test
    void anIdWithNothingReadableIsKeptAndCounted() {
        TtsTextNormalizer.Result result = normalizer.normalizeWithReport("看 a:__ 这个");

        assertTrue(result.text().contains("a:__"), "读不出来的 ID 原样保留：" + result.text());
        assertEquals(1, result.unresolvedIdentifiers());
    }

    @Test
    void coordinateCommasAreRemovedSoTheNumbersDoNotPause() {
        String spoken = normalizer.normalize("去 120,64,-300 那个箱子");

        assertEquals("去 120 64 -300 那个箱子", spoken, "逗号必须消失，否则会出现三次怪停顿");
        assertFalse(spoken.contains(","));
    }

    @Test
    void ellipsisAndDashesCollapseWithoutChangingTheirPunctuation() {
        String spoken = normalizer.normalize("我想想……再说——好吧");

        assertEquals("我想想…再说—好吧", spoken);
    }

    @Test
    void englishContractionsAndCommasPassThroughUnchanged() {
        String sentence = "Whenever you're ready, let's begin.";
        TtsTextNormalizer.ScriptCoverage zonos3 =
                TtsTextNormalizer.ScriptCoverage.fromSupportedScripts(java.util.List.of("HAN", "LATIN"));

        assertEquals(sentence, normalizer.normalizeWithReport(sentence, zonos3).text());
    }

    @Test
    void repeatedPauseMarksCollapseToTheOriginalMark() {
        assertEquals("Wait, then go.好，继续。", normalizer.normalize("Wait,,, then go.好，，继续。"));
    }

    @Test
    void bracketsAreRemovedButTheirContentStays() {
        assertEquals("铁砧 仅创造模式 可以修", normalizer.normalize("铁砧（仅创造模式）可以修"));
        assertEquals("anvil optional 也能修", normalizer.normalize("anvil (optional) 也能修"));
    }

    @Test
    void thinkingBlocksNeverReachSpeech() {
        assertEquals("好了", normalizer.normalize("<think>我这里想了一堆</think>好了"));
        assertEquals("好了", normalizer.normalize("好了<think/>"));
    }

    @Test
    void nullAndBlankBecomeEmpty() {
        assertEquals("", normalizer.normalize(null));
        assertEquals("", normalizer.normalize("   "));
        assertEquals(0, normalizer.normalizeWithReport(null).unresolvedIdentifiers());
    }

    @Test
    void normalizingTwiceEqualsNormalizingOnce() {
        for (String raw : new String[]{
                "**结论**：去 [wiki](https://x) 看 😀（注：别念）120,64,-300",
                "- 第一步\n- 第二步……",
                "```\nminecraft:anvil\n```\n就这样",
                "a:__ 和 b:c_d",
                "干净的一句话，没有符号。",
                ""
        }) {
            String once = normalizer.normalize(raw);
            String twice = normalizer.normalize(once);

            assertEquals(once, twice, "幂等被破坏：" + raw);
        }
    }

    private static final TtsTextNormalizer.ScriptCoverage HAN_ONLY =
            TtsTextNormalizer.ScriptCoverage.fromSupportedScripts(java.util.List.of("HAN"));
    private static final TtsTextNormalizer.ScriptCoverage LATIN_ONLY =
            TtsTextNormalizer.ScriptCoverage.fromSupportedScripts(java.util.List.of("LATIN"));

    @Test
    void aModelWithoutEnglishNeverSeesLatinLetters() {
        assertEquals("你好 今天 吗", normalizer.normalizeWithReport("你好 world 今天 hello 吗", HAN_ONLY).text(),
                "a Chinese-only model has no phonemes for English letters; keeping them is what it reads as noise");
        String once = normalizer.normalizeWithReport("你好 world 今天 hello 吗", HAN_ONLY).text();
        assertEquals(once, normalizer.normalizeWithReport(once, HAN_ONLY).text(), "脚本过滤必须幂等");
        assertEquals("你好 吗", normalizer.normalizeWithReport("café ＡＢＣ 你好 吗", HAN_ONLY).text(),
                "带重音与全角的拉丁字母同样不能被这个模型念出来");
    }

    @Test
    void anEnglishOnlyModelNeverSeesHanCharacters() {
        assertEquals("the sunset", normalizer.normalizeWithReport("好的，我们去看 the sunset。", LATIN_ONLY).text(),
                "an English model has no phonemes for Han characters; that is the mirror of the Latin rule");
        assertEquals("world", normalizer.normalizeWithReport("你好 world", LATIN_ONLY).text());
        assertEquals("", normalizer.normalizeWithReport("我们去看", LATIN_ONLY).text(),
                "Chinese through an English model is the noise the player reports as gibberish");
        assertEquals("好的，我们去看 。", normalizer.normalizeWithReport("好的，我们去看 the sunset。", HAN_ONLY).text(),
                "a Chinese model keeps the Chinese and drops the English half");
    }

    @Test
    void removedCharactersAreCountedPerScriptSoTheReasonCanBeNamed() {
        TtsTextNormalizer.Result englishText = normalizer.normalizeWithReport("hello world", HAN_ONLY);
        assertEquals("", englishText.text());
        assertEquals(10, englishText.removedCharacters(TtsTextNormalizer.Script.LATIN), "被丢掉的拉丁字母数决定拒绝理由");
        assertEquals(0, englishText.removedCharacters(TtsTextNormalizer.Script.HAN));

        TtsTextNormalizer.Result chineseText = normalizer.normalizeWithReport("我们去看", LATIN_ONLY);
        assertEquals("", chineseText.text());
        assertEquals(4, chineseText.removedCharacters(TtsTextNormalizer.Script.HAN));
        assertEquals(0, chineseText.removedCharacters(TtsTextNormalizer.Script.LATIN));

        assertEquals("", normalizer.normalizeWithReport("Hello, world!", HAN_ONLY).text(),
                "标点不该剩下，否则中文模型会收到一串纯符号");
        assertEquals(0, normalizer.normalizeWithReport("hello world", LATIN_ONLY).totalRemovedCharacters(),
                "说英文的模型一个字母都不该丢");
        assertEquals(0, normalizer.normalizeWithReport("你好 吗", HAN_ONLY).totalRemovedCharacters());
    }

    @Test
    void unknownCoverageKeepsMixedTextAndDeclaredLatinCoverageFiltersHan() {
        assertEquals("你好 world", normalizer.normalize("你好 world"));
        assertEquals("world", normalizer.normalizeWithReport("你好 world", LATIN_ONLY).text(),
                "an English model keeps the Latin and drops the Han half");
    }

    @Test
    void unknownCoverageKeepsEveryScript() {
        TtsTextNormalizer.ScriptCoverage unknown = TtsTextNormalizer.ScriptCoverage.fromSupportedScripts(null);
        assertTrue(unknown.canSpeak(TtsTextNormalizer.Script.LATIN), "没有文字系统声明时不猜，保留文本");
        assertTrue(unknown.canSpeak(TtsTextNormalizer.Script.HAN));
        assertEquals("你好 world", normalizer.normalizeWithReport("你好 world", unknown).text());
        assertEquals("你好 world", normalizer.normalizeWithReport("你好 world").text());
    }

    @Test
    void catalogScriptDeclarationsAreIndependentOfLanguageTags() {
        TtsTextNormalizer.ScriptCoverage empty =
                TtsTextNormalizer.ScriptCoverage.fromSupportedScripts(java.util.List.of());
        TtsTextNormalizer.ScriptCoverage latin =
                TtsTextNormalizer.ScriptCoverage.fromSupportedScripts(java.util.List.of("latin"));
        TtsTextNormalizer.ScriptCoverage bilingual =
                TtsTextNormalizer.ScriptCoverage.fromSupportedScripts(java.util.List.of("HAN", "LATIN"));

        assertTrue(empty.canSpeak(TtsTextNormalizer.Script.HAN), "no declaration means unknown coverage");
        assertTrue(latin.canSpeak(TtsTextNormalizer.Script.LATIN));
        assertFalse(latin.canSpeak(TtsTextNormalizer.Script.HAN));
        assertTrue(bilingual.canSpeak(TtsTextNormalizer.Script.HAN));
        assertTrue(bilingual.canSpeak(TtsTextNormalizer.Script.LATIN));
        TtsTextNormalizer.ScriptCoverage unknownIdentifier =
                TtsTextNormalizer.ScriptCoverage.fromSupportedScripts(java.util.List.of("HAN", "FUTURE_SCRIPT"));
        assertTrue(unknownIdentifier.canSpeak(TtsTextNormalizer.Script.LATIN),
                "unknown metadata keeps all text instead of guessing");
        assertTrue(unknownIdentifier.canSpeak(TtsTextNormalizer.Script.HAN));
    }

    @Test
    void aModelCanDeclareAllThreeJapaneseWritingSystems() {
        TtsTextNormalizer.ScriptCoverage japanese =
                TtsTextNormalizer.ScriptCoverage.fromSupportedScripts(
                        java.util.List.of("HAN", "HIRAGANA", "KATAKANA"));

        assertTrue(japanese.canSpeak(TtsTextNormalizer.Script.HAN), "Japanese uses Han characters too");
        assertTrue(japanese.canSpeak(TtsTextNormalizer.Script.HIRAGANA));
        assertTrue(japanese.canSpeak(TtsTextNormalizer.Script.KATAKANA));
        assertFalse(japanese.canSpeak(TtsTextNormalizer.Script.LATIN));
    }

    @Test
    void everyWritingSystemAModelCannotSayIsDroppedAndCounted() {
        // The hole this closes: before the table existed, only Latin and Han were ever filtered, so any other
        // script reached a model that had no phonemes for it.
        assertEquals("ok", normalizer.normalizeWithReport("こんにちは ok", LATIN_ONLY).text());
        assertEquals("ok", normalizer.normalizeWithReport("Привет ok", LATIN_ONLY).text());
        assertEquals("ok", normalizer.normalizeWithReport("안녕 ok", LATIN_ONLY).text());
        assertEquals("ok", normalizer.normalizeWithReport("你好 ok", LATIN_ONLY).text());
        assertEquals("", normalizer.normalizeWithReport("สวัสดี", LATIN_ONLY).text());
        assertEquals("你好", normalizer.normalizeWithReport("你好 Привет", HAN_ONLY).text(),
                "a Chinese model keeps Han and drops every other script, not just Latin");

        assertEquals(6, normalizer.normalizeWithReport("Привет", LATIN_ONLY)
                .removedCharacters(TtsTextNormalizer.Script.CYRILLIC));
        assertEquals(5, normalizer.normalizeWithReport("こんにちは", LATIN_ONLY)
                .removedCharacters(TtsTextNormalizer.Script.HIRAGANA));
        assertEquals(2, normalizer.normalizeWithReport("안녕", LATIN_ONLY)
                .removedCharacters(TtsTextNormalizer.Script.HANGUL));
    }

    @Test
    void eachWritingSystemNamesItsOwnDiagnosticAttribute() {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (TtsTextNormalizer.Script script : TtsTextNormalizer.Script.values()) {
            assertTrue(names.add(script.attributeName()), "attribute name collides: " + script);
        }
        assertEquals("removedLatin", TtsTextNormalizer.Script.LATIN.attributeName());
        assertEquals("removedHan", TtsTextNormalizer.Script.HAN.attributeName());
    }
}
