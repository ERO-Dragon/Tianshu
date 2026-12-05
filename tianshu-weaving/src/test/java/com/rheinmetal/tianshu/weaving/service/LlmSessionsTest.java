package com.rheinmetal.tianshu.weaving.service;

import com.rheinmetal.tianshu.weaving.contract.LLMSessionPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload.MessageItemPayload;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.nio.file.Files;
import java.nio.file.Path;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.weaving.contract.LLMToolSpecPayload;
import org.junit.jupiter.api.io.TempDir;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class LlmSessionsTest {
    @TempDir
    Path cache;

    @Test
    void byteLimitRollsBackPartialUtf8WritesAndAllowsOlderLargerRecords() throws Exception {
        var old = new LlmSessions(2, 30, System::nanoTime, cache);
        String owner = "owner";
        String id = old.manage(owner, new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, null)).sessionId();
        try (var turn = old.begin(owner, id, List.of(MessageItemPayload.user("old")))) {
            turn.commit(MessageItemPayload.assistant("存".repeat(10000)), null);
        }
        var smaller = new LlmSessions(2, 30, System::nanoTime, cache, 12000);
        smaller.manage(owner, new LLMSessionPayload(LLMSessionPayload.Action.RESUME, id, null));
        var base = LlmSessionArchive.locate(cache, owner, id).file();
        var journal = base.resolveSibling(base.getFileName() + "l");
        var original = Files.readAllBytes(journal);
        try (var turn = smaller.begin(owner, id, List.of(MessageItemPayload.user("large")))) {
            assertEquals("LLM_SESSION_RECORD_TOO_LARGE", assertThrows(LlmRequestRejectedException.class,
                    () -> turn.commit(MessageItemPayload.assistant("存".repeat(10000)), null)).code());
        }
        assertArrayEquals(original, Files.readAllBytes(journal));
        try (var turn = smaller.begin(owner, id, List.of(MessageItemPayload.user("small")))) {
            assertEquals(3, turn.messages().size());
            turn.commit(MessageItemPayload.assistant("ok"), null);
        }
        assertEquals(4, new LlmSessions(2, 30, System::nanoTime, cache, 512).read(owner, id).messages().size());
        assertEquals("LLM_SESSION_RECORD_TOO_LARGE", assertThrows(LlmRequestRejectedException.class, () ->
                smaller.manage(owner, new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, "建".repeat(10000)))).code());
        assertEquals(1, LlmSessionArchive.list(cache, owner).size());
    }

    @Test
    void freshServiceResumesCommittedHistoryAndOriginalToolOrder() {
        var sessions = new LlmSessions(2, 30, System::nanoTime, cache);
        var tools = List.of(LLMToolSpecPayload.noArguments("lookup", "lookup"),
                LLMToolSpecPayload.noArguments("count", "count"));
        String id = sessions.manage("owner", new LLMSessionPayload(
                LLMSessionPayload.Action.CREATE, null, "system", tools)).sessionId();
        try (var turn = sessions.begin("owner", id, List.of(MessageItemPayload.user("first")))) {
            turn.commit(MessageItemPayload.assistant("answer"), null);
        }
        var restarted = new LlmSessions(2, 30, System::nanoTime, cache);
        var resume = new LLMSessionPayload(LLMSessionPayload.Action.RESUME, id, null);
        assertEquals("LLM_SESSION_NOT_FOUND", assertThrows(LlmRequestRejectedException.class,
                () -> restarted.manage("other", resume)).code());
        assertEquals(3, restarted.manage("owner", resume).messages().size());
        try (var turn = restarted.begin("owner", id, List.of(MessageItemPayload.user("next")))) {
            assertEquals(tools, turn.tools());
            assertEquals(4, turn.messages().size());
        }
    }

    @Test
    void archiveContainsOnlyCommittedMessagesAndSurvivesClose() throws Exception {
        var sessions = new LlmSessions(2, 30, System::nanoTime, cache);
        String owner = "module.test";
        String id = sessions.manage(owner, new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, "提示")).sessionId();
        Path archive;
        try (var files = Files.list(cache.resolve(owner))) {
            archive = files.findFirst().orElseThrow();
        }
        assertTrue(archive.getFileName().toString().matches("\\d{4}-\\d{2}-\\d{2}_" + id + "\\.json"));
        var assistant = new MessageItemPayload("assistant", "回复", "", List.of(), "思考");
        try (var turn = sessions.begin(owner, id, List.of(MessageItemPayload.user("问题")))) {
            turn.commit(assistant, null);
        }
        var journal = archive.resolveSibling(archive.getFileName() + "l");
        String committed = Files.readString(journal);
        try (var cancelled = sessions.begin(owner, id, List.of(MessageItemPayload.user("取消")))) {
            assertEquals(4, cancelled.messages().size());
        }
        sessions.manage(owner, new LLMSessionPayload(LLMSessionPayload.Action.CLOSE, id, null));
        assertEquals(committed, Files.readString(journal));
        var base = JsonParser.parseString(Files.readString(archive)).getAsJsonObject();
        assertEquals(id, base.get("sessionId").getAsString());
        assertEquals(owner, base.get("owner").getAsString());
        assertEquals(1, base.getAsJsonArray("messages").size());
        var delta = JsonParser.parseString(committed).getAsJsonObject().getAsJsonArray("messages");
        assertEquals(2, delta.size());
        assertEquals("思考", delta.get(1).getAsJsonObject().get("thinkingContent").getAsString());

        Files.writeString(journal, "{", java.nio.file.StandardOpenOption.APPEND);
        var restarted = new LlmSessions(2, 30, System::nanoTime, cache);
        assertEquals(3, restarted.manage(owner, new LLMSessionPayload(LLMSessionPayload.Action.RESUME, id, null)).messages().size());
        try (var next = restarted.begin(owner, id, List.of(MessageItemPayload.user("继续")))) {
            next.commit(MessageItemPayload.assistant("完成"), null);
        }
        assertTrue(Files.readString(journal).startsWith(committed));
        assertEquals(2, Files.readAllLines(journal).size());
        assertEquals(5, new LlmSessions(2, 30, System::nanoTime, cache).read(owner, id).messages().size());
    }

    @Test
    void legacySnapshotRemainsReadableWhenNewTurnsAreAppended() throws Exception {
        var base = LlmSessionArchive.create(cache, "owner");
        Files.createDirectories(base.file().getParent());
        String legacy = """
                {"owner":"owner","sessionId":"%s","messages":[{"role":"user","content":"旧问题"},
                {"role":"assistant","content":"旧回复"}]}
                """.formatted(base.id());
        Files.writeString(base.file(), legacy);
        String id = base.id().toString();
        var sessions = new LlmSessions(2, 30, System::nanoTime, cache);
        sessions.manage("owner", new LLMSessionPayload(LLMSessionPayload.Action.RESUME, id, null));
        try (var next = sessions.begin("owner", id, List.of(MessageItemPayload.user("新问题")))) {
            next.commit(MessageItemPayload.assistant("新回复"), null);
        }
        assertEquals(legacy, Files.readString(base.file()));
        assertEquals(4, base.load().messages().size());
    }

    @Test
    void staleWriterCannotTruncateAnotherCompletedTurn() {
        var original = new LlmSessions(2, 30, System::nanoTime, cache);
        var id = original.manage("owner", new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, null)).sessionId();
        var stale = new LlmSessions(2, 30, System::nanoTime, cache);
        stale.manage("owner", new LLMSessionPayload(LLMSessionPayload.Action.RESUME, id, null));
        try (var first = original.begin("owner", id, List.of(MessageItemPayload.user("first")));
             var second = stale.begin("owner", id, List.of(MessageItemPayload.user("concurrent")))) {
            first.commit(MessageItemPayload.assistant("saved"), null);
            assertEquals("LLM_SESSION_STORAGE_FAILED", assertThrows(LlmRequestRejectedException.class,
                    () -> second.commit(MessageItemPayload.assistant("late"), null)).code());
        }
        var disk = new LlmSessions(2, 30, System::nanoTime, cache).read("owner", id);
        assertEquals(List.of("first", "saved"), disk.messages().stream().map(MessageItemPayload::content).toList());
    }

    @Test
    void listAndDeleteRespectOwnershipAndBusyTurns() throws Exception {
        var service = new LlmSessions(2, 30, System::nanoTime, cache);
        var list = new LLMSessionPayload(LLMSessionPayload.Action.LIST, null, null);
        String id = service.manage("alpha", new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, null)).sessionId();
        var delete = new LLMSessionPayload(LLMSessionPayload.Action.DELETE, id, null);
        assertTrue(service.manage("beta", list).sessions().isEmpty());
        assertEquals("LLM_SESSION_NOT_FOUND", assertThrows(LlmRequestRejectedException.class,
                () -> service.manage("beta", delete)).code());
        try (var turn = service.begin("alpha", id, List.of(MessageItemPayload.user("turn")))) {
            assertEquals("LLM_SESSION_BUSY", assertThrows(LlmRequestRejectedException.class,
                    () -> service.manage("alpha", delete)).code());
            turn.commit(MessageItemPayload.assistant("result"), null);
        }
        service.manage("alpha", new LLMSessionPayload(LLMSessionPayload.Action.CLOSE, id, null));
        var restarted = new LlmSessions(2, 30, System::nanoTime, cache);
        assertEquals(id, restarted.manage("alpha", list).sessions().get(0).sessionId());
        restarted.manage("alpha", delete);
        assertTrue(restarted.manage("alpha", list).sessions().isEmpty());
        try (var files = Files.list(cache.resolve("alpha"))) {
            assertEquals(0, files.count());
        }
        assertEquals("LLM_SESSION_NOT_FOUND", assertThrows(LlmRequestRejectedException.class,
                () -> restarted.manage("alpha", new LLMSessionPayload(LLMSessionPayload.Action.RESUME, id, null))).code());
    }

    @Test
    void interruptedDeletionCanBeFinishedAfterRestart() throws Exception {
        var archive = LlmSessionArchive.create(cache, "owner");
        archive.save(List.of(), List.of(), 1024);
        var marker = archive.file().resolveSibling(archive.file().getFileName() + ".deleting");
        var journal = archive.file().resolveSibling(archive.file().getFileName() + "l");
        Files.createFile(journal);
        Files.move(archive.file(), marker);

        var sessions = new LlmSessions(1, 30, System::nanoTime, cache);
        String id = archive.id().toString();
        assertTrue(sessions.manage("owner", new LLMSessionPayload(LLMSessionPayload.Action.LIST, null, null)).sessions().isEmpty());
        assertEquals("LLM_SESSION_NOT_FOUND", assertThrows(LlmRequestRejectedException.class,
                () -> sessions.read("owner", id)).code());
        sessions.manage("owner", new LLMSessionPayload(LLMSessionPayload.Action.DELETE, id, null));
        assertFalse(Files.exists(marker));
        assertFalse(Files.exists(journal));
    }

    @Test
    void fullCapacityRejectsCreationAndResumeWithoutChangingArchives() throws Exception {
        var sessions = new LlmSessions(1, 30, System::nanoTime, cache);
        var create = new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, null);
        String archived = sessions.manage("first", create).sessionId();
        sessions.manage("first", new LLMSessionPayload(LLMSessionPayload.Action.CLOSE, archived, null));
        String active = sessions.manage("second", create).sessionId();
        var resume = new LLMSessionPayload(LLMSessionPayload.Action.RESUME, archived, null);
        assertEquals("LLM_SESSION_LIMIT", assertThrows(LlmRequestRejectedException.class,
                () -> sessions.manage("third", create)).code());
        assertFalse(Files.exists(cache.resolve("third")));
        assertEquals("LLM_SESSION_LIMIT", assertThrows(LlmRequestRejectedException.class,
                () -> sessions.manage("first", resume)).code());
        sessions.manage("second", new LLMSessionPayload(LLMSessionPayload.Action.CLOSE, active, null));
        assertEquals(archived, sessions.manage("first", resume).sessionId());
    }

    @Test
    void activeTurnsSurviveExpiryAndOnlySuccessfulTurnsExtendHistory() {
        AtomicLong clock = new AtomicLong();
        var sessions = new LlmSessions(1, 1, clock::get, cache);
        var create = new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, "system");
        String id = sessions.manage("a", create).sessionId();
        var read = new LLMSessionPayload(LLMSessionPayload.Action.READ, id, null);
        try (var turn = sessions.begin("a", id, List.of(MessageItemPayload.user("retry")))) {
            clock.addAndGet(Duration.ofMinutes(2).toNanos());
            assertEquals("LLM_SESSION_LIMIT", assertThrows(LlmRequestRejectedException.class,
                    () -> sessions.manage("b", create)).code());
            assertEquals(1, sessions.manage("a", read).messages().size());
        }
        try (var turn = sessions.begin("a", id, List.of(MessageItemPayload.user("retry")))) {
            turn.commit(MessageItemPayload.assistant("ok"), null);
        }
        assertEquals(3, sessions.manage("a", read).messages().size());
        clock.addAndGet(Duration.ofMinutes(1).toNanos());
        assertEquals(3, sessions.manage("a", read).messages().size());
        assertNotNull(sessions.manage("b", create).sessionId());
    }
}
