package com.rheinmetal.tianshu.core.config;

import com.rheinmetal.tianshu.api.LogSink;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PropertyModuleConfigStoresTest {
    @TempDir
    Path directory;

    @Test
    void namedStoreIsTheOnlyStoreForItsModuleAndFile() {
        var stores = new PropertyModuleConfigStores(directory, LogSink.NOOP);
        var first = stores.forModule("module.a", "shared");
        assertSame(first, stores.forModule("module.a"));
        assertSame(first, stores.forModule("module.a", "SHARED"));

        first.setString("voice", "selected");
        assertThrows(IllegalStateException.class, () -> stores.forModule("module.a", "second"));
        assertThrows(IllegalStateException.class, () -> stores.forModule("module.b", "Shared"));
        assertThrows(IllegalStateException.class, () -> stores.forModule("SHARED"));

        var second = stores.forModule("module.b", "second");
        second.setString("voice", "other");
        second.save();
        first.save();
        var reopened = new PropertyModuleConfigStores(directory, LogSink.NOOP);
        assertEquals("selected", reopened.forModule("module.a", "shared").getString("voice", ""));
        assertEquals("other", reopened.forModule("module.b", "second").getString("voice", ""));
    }

    @Test
    void defaultStoreAlsoReservesItsFile() {
        var stores = new PropertyModuleConfigStores(directory, LogSink.NOOP);
        var first = stores.forModule("module.a");
        assertSame(first, stores.forModule("module.a", "module.a"));
        assertThrows(IllegalStateException.class, () -> stores.forModule("module.b", "module.a"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ".", "..", "../outside", "sub/file", "sub\\file", "C:other", "NUL", "con.backup"})
    void invalidNamesCannotClaimAStore(String name) {
        var stores = new PropertyModuleConfigStores(directory, LogSink.NOOP);
        assertThrows(IllegalArgumentException.class, () -> stores.forModule(name));
        assertThrows(IllegalArgumentException.class, () -> stores.forModule("module.a", name));
        assertNotNull(stores.forModule("module.a", "valid"));
    }
}
