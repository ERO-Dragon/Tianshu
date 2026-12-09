package com.rheinmetal.tianshu.dubhe.agent.loop;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DubheAgentDigestTest {

    @Test
    void theMemoRendersAsThreeReadableLines() {
        DubheAgentDigest memo = new DubheAgentDigest(
                List.of("把地下室箱子里的木头搬进仓库"),
                List.of("A/B 两箱已搬完", "C 箱上锁"),
                List.of("C 箱上锁暂时打不开", "仓库在上层"));

        String text = memo.render();

        assertEquals("待办：把地下室箱子里的木头搬进仓库\n"
                + "进度：A/B 两箱已搬完；C 箱上锁\n"
                + "关键事实：C 箱上锁暂时打不开；仓库在上层", text);
    }

    @Test
    void anEmptySectionSaysNothingInsteadOfDisappearing() {
        String text = new DubheAgentDigest(List.of("搬木头"), null, null).render();

        assertEquals("待办：搬木头\n进度：无\n关键事实：无", text,
                "缺栏写「无」：少一行会让模型以为那一栏不存在");
    }

    @Test
    void aMemoWithoutOpenWorkIsNotWrittenAtAll() {
        DubheAgentDigest finished = new DubheAgentDigest(null, List.of("搬完了"), List.of("仓库在上层"));

        assertFalse(finished.hasOpenWork(), "待办清空 = 整条备忘录消失");
    }

    @Test
    void theModelAnswerIsParsedBackAndEmptySectionsAreDropped() {
        DubheAgentDigest memo = DubheAgentDigest.fromText(
                "待办：搬木头；清空工作台\n进度：无\n关键事实：仓库在上层\n");

        assertEquals(List.of("搬木头", "清空工作台"), memo.todo());
        assertEquals(List.of(), memo.progress(), "「无」不是一项");
        assertEquals(List.of("仓库在上层"), memo.facts());
    }

    @Test
    void theSameSectionsAreRecognizedInEnglish() {
        DubheAgentDigest memo = DubheAgentDigest.fromText(
                "TODO: move the logs\nPROGRESS: box A done\nFACTS: the chest is locked");

        assertEquals(List.of("move the logs"), memo.todo());
        assertEquals(List.of("box A done"), memo.progress());
        assertEquals(List.of("the chest is locked"), memo.facts());
    }

    @Test
    void anAnswerWithNoSectionIsRejectedRatherThanSilentlyEmpty() {
        assertThrows(IllegalArgumentException.class, () -> DubheAgentDigest.fromText("搬完了，没什么要记的"));
    }

    @Test
    void theTokenCountFollowsTheRenderedText() {
        DubheAgentDigest memo = new DubheAgentDigest(List.of("搬木头"), List.of(), List.of());

        assertTrue(memo.tokens() > 0);
        assertEquals(memo.tokens(), DubheAgentTokenEstimator.estimate(memo.render()));
    }
}