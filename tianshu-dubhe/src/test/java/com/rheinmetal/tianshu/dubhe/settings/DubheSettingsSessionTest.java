package com.rheinmetal.tianshu.dubhe.settings;

import com.rheinmetal.tianshu.api.assembly.ModuleRuntimeServices;
import com.rheinmetal.tianshu.api.tool.ToolAutonomy;
import com.rheinmetal.tianshu.core.runtime.RuntimeRefreshReason;
import com.rheinmetal.tianshu.protocol.status.ModuleStatus;
import com.rheinmetal.tianshu.protocol.status.ModuleStatusQuery;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 设置页的编辑会话：草稿、落盘、以及"哪些改动需要重装模块"。
 *
 * <p>重点守一条：档位是现读的，改完不需要重启；而启用开关、称呼、文字输入开关会改变模块注册本身，必须要求刷新。
 * 这条区分写在 {@code DubheSettingsSession} 里，这里把它钉住。</p>
 */
class DubheSettingsSessionTest {

    @Test
    void aFreshSessionHasNothingToSave() {
        Fixture fixture = new Fixture();

        assertFalse(fixture.session.dirty());
        assertFalse(fixture.session.save().changed(), "nothing was edited, nothing is written");
        assertTrue(fixture.config.writes.isEmpty());
    }

    @Test
    void editingTheTierIsStagedThenPersistedOnSave() {
        Fixture fixture = new Fixture();

        fixture.session.autonomy().set(ToolAutonomy.CONSERVATIVE);

        assertTrue(fixture.session.dirty());
        assertEquals("READ_ONLY", fixture.config.autonomy.name(), "a draft is not a write");

        assertTrue(fixture.session.save().changed());
        assertEquals(ToolAutonomy.CONSERVATIVE, fixture.config.autonomy);
        assertTrue(fixture.config.saved, "the transaction persists through the config, not per field");
    }

    @Test
    void aTierChangeAloneDoesNotForceAModuleReload() {
        Fixture fixture = new Fixture();

        fixture.session.autonomy().set(ToolAutonomy.CONSERVATIVE);
        fixture.session.save();

        assertTrue(fixture.services.refreshes.isEmpty(),
                "the tier is read at call time, so the module keeps running");
    }

    @Test
    void aChangeThatAltersRegistrationAsksForAReload() {
        Fixture fixture = new Fixture();

        fixture.session.enabled().set(false);
        fixture.session.save();

        assertEquals(List.of(RuntimeRefreshReason.RESOURCE_CHANGED), fixture.services.refreshes);
    }

    @Test
    void resetPutsEveryDraftBack() {
        Fixture fixture = new Fixture();

        fixture.session.autonomy().set(ToolAutonomy.FULL);
        fixture.session.wakeWord().set("天枢");

        fixture.session.reset();

        assertFalse(fixture.session.dirty());
        assertEquals(ToolAutonomy.READ_ONLY, fixture.session.autonomy().get());
    }

    /** The session over a recording config and a recording runtime. */
    private static final class Fixture {
        private final RecordingConfig config = new RecordingConfig();
        private final RecordingServices services = new RecordingServices();
        private final DubheSettingsSession session = new DubheSettingsSession(config, services);
    }

    private static final class RecordingConfig implements DubheSettingsAccess {
        private ToolAutonomy autonomy = ToolAutonomy.READ_ONLY;
        private boolean saved;
        private final List<String> writes = new ArrayList<>();

        @Override
        public boolean assistantEnabled() {
            return true;
        }

        @Override
        public void setAxEnabled(boolean enabled) {
            writes.add("enabled=" + enabled);
        }

        @Override
        public String wakeWord() {
            return "";
        }

        @Override
        public void setAxWakeWord(String wakeWord) {
            writes.add("wakeWord=" + wakeWord);
        }

        @Override
        public boolean isAxReplySpeechEnabled() {
            return true;
        }

        @Override
        public void setAxReplySpeechEnabled(boolean enabled) {
            writes.add("speech=" + enabled);
        }

        @Override
        public boolean chatThinkingEnabled() {
            return false;
        }

        @Override
        public void setAxChatThinkingEnabled(boolean enabled) {
            writes.add("thinking=" + enabled);
        }

        @Override
        public boolean allowInterruption() {
            return true;
        }

        @Override
        public void setAxAllowInterruption(boolean enabled) {
            writes.add("interrupt=" + enabled);
        }

        @Override
        public boolean textInputEnabled() {
            return true;
        }

        @Override
        public void setAxTextInputEnabled(boolean enabled) {
            writes.add("textInput=" + enabled);
        }

        @Override
        public ToolAutonomy autonomy() {
            return autonomy;
        }

        @Override
        public void setAxAutonomy(ToolAutonomy autonomy) {
            this.autonomy = autonomy;
            writes.add("autonomy=" + autonomy);
        }

        @Override
        public boolean playerBubbleEnabled() {
            return false;
        }

        @Override
        public void setPlayerBubbleEnabled(boolean enabled) {
            writes.add("playerBubble=" + enabled);
        }

        @Override
        public boolean partnerBubbleEnabled() {
            return false;
        }

        @Override
        public void setPartnerBubbleEnabled(boolean enabled) {
            writes.add("partnerBubble=" + enabled);
        }

        @Override
        public boolean replyChatEnabled() {
            return false;
        }

        @Override
        public void setReplyChatEnabled(boolean enabled) {
            writes.add("replyChat=" + enabled);
        }

        @Override
        public void save() {
            saved = true;
        }
    }

    private static final class RecordingServices implements ModuleRuntimeServices {
        private final List<RuntimeRefreshReason> refreshes = new ArrayList<>();

        @Override
        public <T> Optional<T> findService(Class<T> type) {
            return Optional.empty();
        }

        @Override
        public <T> T requireService(Class<T> type) {
            throw new IllegalStateException("no service: " + type);
        }

        @Override
        public void requestRefresh(RuntimeRefreshReason reason) {
            refreshes.add(reason);
        }

        @Override
        public List<ModuleStatus> queryModuleStatuses(ModuleStatusQuery query) {
            return List.of();
        }
    }
}