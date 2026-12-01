package com.rheinmetal.tianshu.dubhe.settings;

import com.rheinmetal.tianshu.api.config.ModuleConfigStore;
import com.rheinmetal.tianshu.api.tool.ToolAutonomy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 三档授权的存档一侧：默认、写入、以及"选档即确认"。
 *
 * <p>这里特意测 {@code autonomyConsent()} 非空：接口的默认实现返回 {@code null}（表示"不持久化，也就不拦"），
 * 而本模块有存档目录，必须真的拦。曾经漏了覆盖，导致 G53 的首次询问在生产里从未触发。
 */
class DubheConfigAutonomyTest {

    @TempDir
    Path directory;

    @Test
    void anUntoldAssistantReadsOnly() {
        DubheConfig config = config(new MapStore());

        assertEquals(ToolAutonomy.READ_ONLY, config.autonomy());
    }

    @Test
    void theConsentRecordIsPersistedNotDropped() {
        DubheConfig config = config(new MapStore());

        assertNotNull(config.autonomyConsent(),
                "a module with a config directory must keep its own consent record");
    }

    @Test
    void choosingATierInTheSettingsIsThatTiersConsent() {
        MapStore store = new MapStore();
        DubheConfig config = config(store);

        config.setAxAutonomy(ToolAutonomy.CONSERVATIVE);

        assertEquals("CONSERVATIVE", store.values.get("autonomy"));
        assertEquals(ToolAutonomy.CONSERVATIVE, config.autonomy());
        assertFalse(config.autonomyConsent().needsConsent(ToolAutonomy.CONSERVATIVE),
                "picking a tier is the player's answer for that tier");
        assertTrue(config.autonomyConsent().needsConsent(ToolAutonomy.FULL),
                "and it says nothing about the tier above it");
    }

    @Test
    void anUnreadableStoredTierFallsBackToReadOnly() {
        MapStore store = new MapStore();
        store.values.put("autonomy", "not a tier");

        assertEquals(ToolAutonomy.READ_ONLY, config(new MapStore()).autonomy());
        assertEquals(ToolAutonomy.READ_ONLY, config(store).autonomy());
    }

    private DubheConfig config(ModuleConfigStore store) {
        return new DubheConfig(store, directory);
    }

    /** One module's key/value store, in memory; only the string path is exercised here. */
    private static final class MapStore implements ModuleConfigStore {
        private final Map<String, String> values = new HashMap<>();

        @Override
        public String getString(String key, String fallback) {
            return values.getOrDefault(key, fallback);
        }

        @Override
        public boolean getBoolean(String key, boolean fallback) {
            return Boolean.parseBoolean(values.getOrDefault(key, Boolean.toString(fallback)));
        }

        @Override
        public int getInt(String key, int fallback) {
            return values.containsKey(key) ? Integer.parseInt(values.get(key)) : fallback;
        }

        @Override
        public long getLong(String key, long fallback) {
            return values.containsKey(key) ? Long.parseLong(values.get(key)) : fallback;
        }

        @Override
        public double getDouble(String key, double fallback) {
            return values.containsKey(key) ? Double.parseDouble(values.get(key)) : fallback;
        }

        @Override
        public List<String> getStringList(String key, List<String> fallback) {
            return values.containsKey(key) ? List.of(values.get(key).split(",")) : fallback;
        }

        @Override
        public void setString(String key, String value) {
            values.put(key, value);
        }

        @Override
        public void setBoolean(String key, boolean value) {
            values.put(key, Boolean.toString(value));
        }

        @Override
        public void setInt(String key, int value) {
            values.put(key, Integer.toString(value));
        }

        @Override
        public void setLong(String key, long value) {
            values.put(key, Long.toString(value));
        }

        @Override
        public void setDouble(String key, double value) {
            values.put(key, Double.toString(value));
        }

        @Override
        public void setStringList(String key, List<String> values) {
            this.values.put(key, String.join(",", values));
        }

        @Override
        public void save() {
            // In memory: a set already landed.
        }
    }
}