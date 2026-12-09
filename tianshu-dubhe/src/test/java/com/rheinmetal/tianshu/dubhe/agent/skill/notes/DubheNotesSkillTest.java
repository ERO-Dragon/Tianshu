package com.rheinmetal.tianshu.dubhe.agent.skill.notes;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkill;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DubheNotesSkillTest {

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
        return note(root).executor().execute(null, args).join();
    }

    @Test
    void whatWasWrittenComesBackThroughRead(@TempDir Path temp) {
        JsonObject written = call(temp, args("write", "scan-1", "扫到 200 个方块"));

        assertEquals("OK", written.get("outcome").getAsString());
        JsonObject back = call(temp, args("read", "scan-1", null));
        assertEquals("扫到 200 个方块", back.get("text").getAsString(), "写出去就能取回来");
    }

    @Test
    void listingShowsTheNotesThatExist(@TempDir Path temp) {
        call(temp, args("write", "b-note", "二"));
        call(temp, args("write", "a-note", "一"));

        JsonObject listed = call(temp, args("list", null, null));

        assertEquals("[\"a-note\",\"b-note\"]", listed.get("names").toString(), "按名字排序，不带扩展名");
    }

    @Test
    void aNameThatCouldLeaveTheNotesDirectoryIsRefused(@TempDir Path temp) {
        JsonObject refused = call(temp, args("write", "../escape", "x"));

        assertEquals("FAILED", refused.get("outcome").getAsString());
        assertEquals("BAD_NAME", refused.get("reason").getAsString());
    }

    @Test
    void anAbsolutePathIsRefusedToo(@TempDir Path temp) {
        assertEquals("BAD_NAME", call(temp, args("write", "/etc/passwd", "x")).get("reason").getAsString());
    }

    @Test
    void aNoteOverThePerFileCeilingIsRefused(@TempDir Path temp) {
        JsonObject refused = call(temp, args("write", "big", "x".repeat(DubheNotesSkill.MAX_CONTENT_CHARS + 1)));

        assertEquals("CONTENT_TOO_LONG", refused.get("reason").getAsString());
    }

    @Test
    void readingAMissingNoteSaysSoInsteadOfInventingContent(@TempDir Path temp) {
        assertEquals("NOT_FOUND", call(temp, args("read", "nothing-here", null)).get("reason").getAsString());
    }

    @Test
    void anUnknownActionIsRefused(@TempDir Path temp) {
        assertEquals("BAD_ACTION", call(temp, args("delete", "x", null)).get("reason").getAsString());
    }

    @Test
    void theNoteLandsInTheGivenDirectoryOnly(@TempDir Path temp) {
        call(temp, args("write", "kept", "内容"));

        assertTrue(Files.isRegularFile(temp.resolve("kept.txt")));
        assertEquals(1, temp.toFile().listFiles().length);
    }

    @Test
    void theToolDeclaresThreeActionsAndNoUndeclaredOnes(@TempDir Path temp) {
        JsonObject action = note(temp).spec().inputSchema()
                .getAsJsonObject("properties").getAsJsonObject("action");

        assertEquals("[\"write\",\"read\",\"list\"]", action.getAsJsonArray("enum").toString());
        assertTrue(note(temp).spec().budget() != null, "没有预算就是 bug");
    }
}