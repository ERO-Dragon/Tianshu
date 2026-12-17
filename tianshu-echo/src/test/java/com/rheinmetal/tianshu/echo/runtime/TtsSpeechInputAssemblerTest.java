package com.rheinmetal.tianshu.echo.runtime;

import com.rheinmetal.tianshu.echo.contract.TtsTextInputMode;
import com.rheinmetal.tianshu.echo.text.TtsTextNormalizer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsSpeechInputAssemblerTest {
    @Test
    void sessionIdentityIncludesRealSourceId() {
        TtsSpeechSessionKey ax = TtsSpeechSessionKey.of("module.dubhe", 42L, 3, "a");
        TtsSpeechSessionKey npc = TtsSpeechSessionKey.of("other.npc", 42L, 3, "b");

        assertNotEquals(ax, npc);
    }

    @Test
    void sentenceStreamDoesNotSplitCallerDefinedSentence() {
        TtsSpeechInputAssembler assembler = new TtsSpeechInputAssembler();
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("module.dubhe", 1L, 1, "e1");

        TtsSpeechInputAssembler.Batch batch = assembler.accept(
                key,
                TtsTextInputMode.SENTENCE_STREAM,
                "first. second.",
                false
        );

        assertTrue(batch.opened());
        assertFalse(batch.ended());
        assertEquals(List.of("first. second."), batch.sentences());
        assertEquals(key, batch.ref().key());
    }

    @Test
    void rawStreamSegmentsAcrossChunksAndOnlyEndsExplicitly() {
        TtsSpeechInputAssembler assembler = new TtsSpeechInputAssembler();
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("other.npc", 2L, 1, "e2");

        TtsSpeechInputAssembler.Batch first = assembler.accept(key, TtsTextInputMode.RAW_TEXT_STREAM, "hello ", false);
        TtsSpeechInputAssembler.Batch second = assembler.accept(key, TtsTextInputMode.RAW_TEXT_STREAM, "world. tail", false);
        TtsSpeechInputAssembler.Batch end = assembler.accept(key, TtsTextInputMode.RAW_TEXT_STREAM, "", true);

        assertTrue(first.sentences().isEmpty());
        assertEquals(List.of("hello world."), second.sentences());
        assertFalse(second.ended());
        assertEquals(List.of("tail"), end.sentences());
        assertTrue(end.ended());
        assertEquals(first.ref(), second.ref());
        assertEquals(first.ref(), end.ref());
    }

    @Test
    void documentIsSegmentedAndClosedInOneAdmission() {
        TtsSpeechInputAssembler assembler = new TtsSpeechInputAssembler();
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("system", 0L, 0, "document");

        TtsSpeechInputAssembler.Batch batch = assembler.accept(
                key,
                TtsTextInputMode.DOCUMENT,
                "one. two.",
                true
        );

        assertTrue(batch.opened());
        assertTrue(batch.ended());
        assertEquals(List.of("one.", "two."), batch.sentences());
    }

    @Test
    void scriptLossBelongsToTheStreamAndSurvivesTheEndPacket() {
        TtsSpeechInputAssembler assembler = new TtsSpeechInputAssembler();
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("module.dubhe", 7L, 1, "e7");

        TtsSpeechInputAssembler.Batch first = assembler.accept(
                key, TtsTextInputMode.SENTENCE_STREAM, "Hello there.", false);
        assembler.noteScriptLoss(first.ref(), java.util.Map.of(TtsTextNormalizer.Script.LATIN, 10), false);
        TtsSpeechInputAssembler.Batch second = assembler.accept(
                key, TtsTextInputMode.SENTENCE_STREAM, "How are you?", false);
        assembler.noteScriptLoss(second.ref(), java.util.Map.of(TtsTextNormalizer.Script.LATIN, 9), false);

        TtsSpeechInputAssembler.Batch end = assembler.accept(key, TtsTextInputMode.SENTENCE_STREAM, "", true);

        assertTrue(end.ended());
        assertEquals(first.ref(), end.ref());
        TtsSpeechInputAssembler.ScriptLoss loss = assembler.scriptLoss(end.ref());
        assertEquals(19, loss.totalRemovedCharacters(), "the count is the stream's, not the last packet's");
        assertFalse(loss.spoke());
        assertTrue(loss.silent(), "a stream that never spoke and lost text is worth one report");
    }

    @Test
    void anEndedStreamIsClosedForInputButKeepsItsRecordUntilFinish() {
        TtsSpeechInputAssembler assembler = new TtsSpeechInputAssembler();
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("module.dubhe", 8L, 1, "e8");

        TtsSpeechInputAssembler.Batch first = assembler.accept(
                key, TtsTextInputMode.SENTENCE_STREAM, "Hello.", false);
        assembler.noteScriptLoss(first.ref(), java.util.Map.of(TtsTextNormalizer.Script.LATIN, 5), false);
        assembler.accept(key, TtsTextInputMode.SENTENCE_STREAM, "", true);

        assertFalse(assembler.isOpen(first.ref()), "an ended stream cannot take more text");
        assertEquals(5, assembler.scriptLoss(first.ref()).totalRemovedCharacters());

        assembler.finish(first.ref());
        assertEquals(TtsSpeechInputAssembler.ScriptLoss.NONE, assembler.scriptLoss(first.ref()));
    }

    @Test
    void aPacketAfterEndOpensAFreshStreamWithACleanRecord() {
        TtsSpeechInputAssembler assembler = new TtsSpeechInputAssembler();
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("module.dubhe", 9L, 1, "e9");

        TtsSpeechInputAssembler.Batch first = assembler.accept(
                key, TtsTextInputMode.SENTENCE_STREAM, "Hello.", false);
        assembler.noteScriptLoss(first.ref(), java.util.Map.of(TtsTextNormalizer.Script.LATIN, 5), false);
        assembler.accept(key, TtsTextInputMode.SENTENCE_STREAM, "", true);

        TtsSpeechInputAssembler.Batch next = assembler.accept(
                key, TtsTextInputMode.SENTENCE_STREAM, "你好", false);

        assertTrue(next.opened(), "the old stream ended; this packet belongs to a new one");
        assertNotEquals(first.ref(), next.ref());
        assertEquals(key, next.ref().key());
        assertEquals(5, assembler.scriptLoss(first.ref()).totalRemovedCharacters(),
                "opening a new generation must not replace the old generation's accounting");
        assertEquals(TtsSpeechInputAssembler.ScriptLoss.NONE, assembler.scriptLoss(next.ref()));

        assembler.noteScriptLoss(next.ref(), java.util.Map.of(TtsTextNormalizer.Script.HAN, 4), false);
        assembler.finish(first.ref());
        assembler.cancel(first.ref());

        assertTrue(assembler.isOpen(next.ref()), "stale cleanup must not close a reopened stream");
        assertEquals(4, assembler.scriptLoss(next.ref()).totalRemovedCharacters());
    }

    @Test
    void aCancelledStreamTakesItsRecordWithIt() {
        TtsSpeechInputAssembler assembler = new TtsSpeechInputAssembler();
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("module.dubhe", 10L, 1, "e10");

        TtsSpeechInputAssembler.Batch batch = assembler.accept(
                key, TtsTextInputMode.SENTENCE_STREAM, "Hello.", false);
        assembler.noteScriptLoss(batch.ref(), java.util.Map.of(TtsTextNormalizer.Script.HAN, 7), false);
        assembler.cancel(batch.ref());

        assertFalse(assembler.isOpen(batch.ref()));
        assertEquals(TtsSpeechInputAssembler.ScriptLoss.NONE, assembler.scriptLoss(batch.ref()));
    }

    @Test
    void eachDocumentGetsItsOwnRefEvenWhenTheLogicalKeyIsReused() {
        TtsSpeechInputAssembler assembler = new TtsSpeechInputAssembler();
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("module.dubhe", 11L, 1, "e11");

        TtsSpeechInputAssembler.Batch first = assembler.accept(key, TtsTextInputMode.DOCUMENT, "First.", true);
        TtsSpeechInputAssembler.Batch second = assembler.accept(key, TtsTextInputMode.DOCUMENT, "Second.", true);

        assertTrue(first.opened());
        assertTrue(second.opened());
        assertNotEquals(first.ref(), second.ref());
    }

    @Test
    void idleAndOpenEnumerationRetainTheStreamGeneration() {
        TtsSpeechInputAssembler assembler = new TtsSpeechInputAssembler();
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("module.dubhe", 12L, 1, "e12");
        TtsSpeechSessionRef ref = assembler.accept(
                key, TtsTextInputMode.SENTENCE_STREAM, "Hello.", false).ref();
        long future = System.currentTimeMillis() + 10_000L;

        assertEquals(java.util.Set.of(ref), assembler.openRefs());
        assertEquals(List.of(ref), assembler.idleRefs(future, 1_000L));
        assertTrue(assembler.endStream(ref).ended());

        TtsSpeechSessionRef reopened = assembler.accept(
                key, TtsTextInputMode.SENTENCE_STREAM, "Again.", false).ref();
        assertNotEquals(ref, reopened);
        assertEquals(List.of(reopened), assembler.idleRefs(future, 1_000L));
        assertTrue(assembler.isOpen(reopened));
        assertTrue(assembler.endStream(ref).sentences().isEmpty());
        assertTrue(assembler.isOpen(reopened), "stale idle cleanup must not end a reopened stream");
    }

    @Test
    void idleCloseRechecksActivityBeforeEndingTheStream() {
        AtomicLong clock = new AtomicLong(1_000L);
        TtsSpeechInputAssembler assembler = new TtsSpeechInputAssembler(clock::get);
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("module.dubhe", 13L, 1, "e13");
        TtsSpeechSessionRef ref = assembler.accept(
                key, TtsTextInputMode.SENTENCE_STREAM, "First.", false).ref();

        assertEquals(List.of(ref), assembler.idleRefs(2_000L, 1_000L));
        clock.set(2_000L);
        assembler.accept(key, TtsTextInputMode.SENTENCE_STREAM, "Second.", false);

        assertTrue(assembler.endIfIdle(ref, clock.get(), 1_000L).isEmpty(),
                "a packet received after the idle scan must keep the same generation open");

        clock.set(3_000L);
        TtsSpeechInputAssembler.Batch ended = assembler.endIfIdle(ref, clock.get(), 1_000L).orElseThrow();
        assertTrue(ended.ended());
        assertFalse(assembler.isOpen(ref));
    }
}
