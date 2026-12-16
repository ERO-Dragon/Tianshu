package com.rheinmetal.tianshu.echo.runtime;

import com.rheinmetal.tianshu.echo.contract.TtsTextInputMode;
import com.rheinmetal.tianshu.echo.text.TtsTextNormalizer;
import org.junit.jupiter.api.Test;

import java.util.List;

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

        assembler.accept(key, TtsTextInputMode.SENTENCE_STREAM, "Hello there.", false);
        assembler.noteScriptLoss(key, java.util.Map.of(TtsTextNormalizer.Script.LATIN, 10), false);
        assembler.accept(key, TtsTextInputMode.SENTENCE_STREAM, "How are you?", false);
        assembler.noteScriptLoss(key, java.util.Map.of(TtsTextNormalizer.Script.LATIN, 9), false);

        TtsSpeechInputAssembler.Batch end = assembler.accept(key, TtsTextInputMode.SENTENCE_STREAM, "", true);

        assertTrue(end.ended());
        TtsSpeechInputAssembler.ScriptLoss loss = assembler.scriptLoss(key);
        assertEquals(19, loss.totalRemovedCharacters(), "the count is the stream's, not the last packet's");
        assertFalse(loss.spoke());
        assertTrue(loss.silent(), "a stream that never spoke and lost text is worth one report");
    }

    @Test
    void anEndedStreamIsClosedForInputButKeepsItsRecordUntilFinish() {
        TtsSpeechInputAssembler assembler = new TtsSpeechInputAssembler();
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("module.dubhe", 8L, 1, "e8");

        assembler.accept(key, TtsTextInputMode.SENTENCE_STREAM, "Hello.", false);
        assembler.noteScriptLoss(key, java.util.Map.of(TtsTextNormalizer.Script.LATIN, 5), false);
        assembler.accept(key, TtsTextInputMode.SENTENCE_STREAM, "", true);

        assertFalse(assembler.isOpen(key), "an ended stream cannot take more text");
        assertEquals(5, assembler.scriptLoss(key).totalRemovedCharacters());

        assembler.finish(key);
        assertEquals(TtsSpeechInputAssembler.ScriptLoss.NONE, assembler.scriptLoss(key));
    }

    @Test
    void aPacketAfterEndOpensAFreshStreamWithACleanRecord() {
        TtsSpeechInputAssembler assembler = new TtsSpeechInputAssembler();
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("module.dubhe", 9L, 1, "e9");

        assembler.accept(key, TtsTextInputMode.SENTENCE_STREAM, "Hello.", false);
        assembler.noteScriptLoss(key, java.util.Map.of(TtsTextNormalizer.Script.LATIN, 5), false);
        assembler.accept(key, TtsTextInputMode.SENTENCE_STREAM, "", true);

        TtsSpeechInputAssembler.Batch next = assembler.accept(
                key, TtsTextInputMode.SENTENCE_STREAM, "你好", false);

        assertTrue(next.opened(), "the old stream ended; this packet belongs to a new one");
        assertEquals(TtsSpeechInputAssembler.ScriptLoss.NONE, assembler.scriptLoss(key));
    }

    @Test
    void aCancelledStreamTakesItsRecordWithIt() {
        TtsSpeechInputAssembler assembler = new TtsSpeechInputAssembler();
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("module.dubhe", 10L, 1, "e10");

        assembler.accept(key, TtsTextInputMode.SENTENCE_STREAM, "Hello.", false);
        assembler.noteScriptLoss(key, java.util.Map.of(TtsTextNormalizer.Script.HAN, 7), false);
        assembler.cancel(key);

        assertFalse(assembler.isOpen(key));
        assertEquals(TtsSpeechInputAssembler.ScriptLoss.NONE, assembler.scriptLoss(key));
    }
}
