package com.rheinmetal.tianshu.dubhe.agent.skill.notes;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkill;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkillContext;
import com.rheinmetal.tianshu.dubhe.shared.scope.DubheScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DubheNotesSkillTest {

    private static final DubheSkillContext TASK = new DubheSkillContext("task-1", "搬木头", DubheScope.unknown());

    private static JsonObject args(String action, String name, String content) {
        JsonObject args = new JsonObject();
        args.addProperty("action", action);
        if (name != null) {
            args.addProperty("name", name);
        }
        if (content != null) {
            args.addProperty("content", content);
        }
        return args;
    }

    private static DubheSkill note(Path root) {
        return DubheNotesSkill.skills(root).get(0);
    }

    private static JsonObject call(Path root, JsonObject args) {
        return call(root, TASK, args);
    }

    private static JsonObject call(Path root, DubheSkillContext context, JsonObject args) {
        return note(root).executor().execute(context, args).join();
    }

    @Test
    void whatWasWrittenComesBackThroughRead(@TempDir Path temp) {
        JsonObject written = call(temp, args("write", "scan-1", "扫到 200 个方块"));

        assertEquals("OK", written.get("outcome").getAsString());
        assertEquals("扫到 200 个方块", call(temp, args("read", "scan-1", null)).get("text").getAsString());
    }

    @Test
    void notesAreIsolatedPerTask(@TempDir Path temp) {
        call(temp, args("write", "scan-1", "属于 task-1"));
        DubheSkillContext other = new DubheSkillContext("task-2", "另一个人", DubheScope.unknown());

        JsonObject missing = call(temp, other, args("read", "scan-1", null));

        assertEquals("NOT_FOUND", missing.get("reason").getAsString(), "另一个任务看不到这份笔记");
    }

    @Test
    void listingShowsTheNotesThatExist(@TempDir Path temp) {
        call(temp, args("write", "b-note", "二"));
        call(temp, args("write", "a-note", "一"));

        assertEquals("[\"a-note\",\"b-note\"]", call(temp, args("list", null, null)).get("names").toString());
    }

    @Test
    void aCallWithoutATaskWritesNothing(@TempDir Path temp) {
        JsonObject refused = call(temp, new DubheSkillContext("", "", DubheScope.unknown()),
                args("write", "scan-1", "x"));

        assertEquals("NO_TASK", refused.get("reason").getAsString(), "笔记按任务隔离，没有任务就不落盘");
        assertFalse(Files.exists(temp.resolve("scan-1")));
    }

    @Test
    void aNameThatCouldLeaveTheTaskDirectoryIsRefused(@TempDir Path temp) {
        assertEquals("BAD_NAME", call(temp, args("write", "../escape", "x")).get("reason").getAsString());
        assertEquals("BAD_NAME", call(temp, args("write", "/etc/passwd", "x")).get("reason").getAsString());
    }

    @Test
    void aNoteOverThePerFileCeilingIsRefused(@TempDir Path temp) {
        JsonObject refused = call(temp, args("write", "big", "x".repeat(DubheNotesSkill.MAX_CONTENT_CHARS + 1)));

        assertEquals("CONTENT_TOO_LONG", refused.get("reason").getAsString());
    }

    @Test
    void anUnknownActionIsRefused(@TempDir Path temp) {
        assertEquals("BAD_ACTION", call(temp, args("delete", "x", null)).get("reason").getAsString());
    }

    @Test
    void theNoteLandsUnderItsOwnTaskDirectory(@TempDir Path temp) {
        call(temp, args("write", "kept", "内容"));

        assertTrue(Files.isRegularFile(temp.resolve("task-1").resolve("kept.txt")));
        assertEquals(1, temp.toFile().listFiles().length, "根下只有任务目录，没有散落的文件");
    }

    @Test
    void purgingATaskRemovesItsNotesAndNobodyElses(@TempDir Path temp) {
        call(temp, args("write", "a", "一"));
        call(temp, new DubheSkillContext("task-2", "", DubheScope.unknown()), args("write", "b", "二"));

        DubheNotesSkill.purge(temp, "task-1");

        assertFalse(Files.exists(temp.resolve("task-1")), "任务结束，它的笔记整份消失");
        assertTrue(Files.isRegularFile(temp.resolve("task-2").resolve("b.txt")), "别的任务不受影响");
    }

    @Test
    void theToolDeclaresThreeActionsAndABudget(@TempDir Path temp) {
        JsonObject action = note(temp).spec().inputSchema()
                .getAsJsonObject("properties").getAsJsonObject("action");

        assertEquals("[\"write\",\"read\",\"list\"]", action.getAsJsonArray("enum").toString());
        assertTrue(note(temp).spec().budget() != null, "没有预算就是 bug");
    }
}