package com.rheinmetal.tianshu.lab.acceptance;

import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.host.ClientTextProvider;
import com.rheinmetal.tianshu.client.host.game.ClientGameContextPort;

import java.util.Locale;

/** The suite can list these cases even in an installation without the optional Presence jar. */
public enum PresenceAcceptanceCase implements AcceptanceCase {
    QUERY("ACC-PRS-1"), ACTIVITY("ACC-PRS-2"), INTERACTION("ACC-PRS-3"),
    WORLD("ACC-PRS-4"), PARTNER("ACC-PRS-5"), REPLY("ACC-PRS-6");

    public interface Probe {
        AcceptanceOutcome check(PresenceAcceptanceCase test, String player) throws Exception;
        boolean replyDemoEnabled();
        void setReplyDemoEnabled(boolean enabled);
    }

    private record Session(ClientTextProvider texts, Probe probe) {}
    private static volatile Session session = new Session(ClientTextProvider.NOOP, null);
    private final String id;

    PresenceAcceptanceCase(String id) {
        this.id = id;
    }

    public static synchronized void bind(ClientTextProvider texts, Probe probe) {
        if (session.probe() != null) session.probe().setReplyDemoEnabled(false);
        session = new Session(texts, probe);
    }

    public static boolean available() {
        return session.probe() != null;
    }

    public static synchronized boolean replyDemoEnabled() {
        return session.probe() != null && session.probe().replyDemoEnabled();
    }

    public static synchronized void setReplyDemoEnabled(boolean enabled) {
        if (session.probe() != null) session.probe().setReplyDemoEnabled(enabled);
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String title() {
        return label(name().toLowerCase(Locale.ROOT));
    }

    public String label(String suffix) {
        String key = "tianshu.gui.lab.presence." + suffix;
        ClientTextProvider texts = session.texts();
        return texts.hasKey(key) ? texts.text(UiText.key(key)) : key;
    }

    @Override
    public AcceptanceOutcome run() throws Exception {
        Probe probe = session.probe();
        if (probe == null) {
            return skip("unavailable");
        }
        String player = AcceptanceEnvironment.readGame(ClientGameContextPort::playerId);
        if (player == null || player.isBlank()) {
            return skip("no_world");
        }
        return probe.check(this, player);
    }

    public AcceptanceOutcome skip(String reason) {
        return AcceptanceOutcome.skip(id(), title(), label(reason));
    }

    public AcceptanceOutcome pass(String detail) {
        return AcceptanceOutcome.pass(id(), title(), detail);
    }
}
