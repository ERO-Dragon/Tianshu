package com.rheinmetal.tianshu.mc.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileBrowserScreenTest {

    @TempDir
    Path directory;

    @Test
    void parentEntryDoesNotMakeAnEmptyDirectoryLookNonEmpty() throws Exception {
        var listing = FileBrowserScreen.read(directory, "png");
        assertTrue(listing.empty());
        assertEquals(1, listing.rows().size(), "the parent directory must remain visible beside the empty notice");

        Files.createFile(directory.resolve("icon.png"));

        assertFalse(FileBrowserScreen.read(directory, "png").empty());
    }
}
