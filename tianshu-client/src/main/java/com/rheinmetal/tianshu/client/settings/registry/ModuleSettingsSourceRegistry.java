package com.rheinmetal.tianshu.client.settings.registry;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.client.api.settings.ModuleSettingsContext;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Settings pages contributed by installed modules and by the active world session.
 *
 * <p>Installation settings remain available from the title screen. Session settings are replaced whenever a
 * world session is assembled and are cleared when it stops. Both use the same registry source contract.</p>
 */
public final class ModuleSettingsSourceRegistry implements TianshuSettingsRegistrySource {

    private final List<TianshuSettingsRegistrySource> installationSources = new CopyOnWriteArrayList<>();
    private volatile List<TianshuSettingsRegistrySource> sessionSources = List.of();
    private final LogSink logs;

    public ModuleSettingsSourceRegistry() {
        this(LogSink.NOOP);
    }

    /** @param logs where a module's broken contribution is reported; without it the page just disappears */
    public ModuleSettingsSourceRegistry(LogSink logs) {
        this.logs = logs == null ? LogSink.NOOP : logs;
    }

    public void add(TianshuSettingsRegistrySource source) {
        if (source != null) {
            installationSources.add(source);
        }
    }

    public void replaceSession(List<TianshuSettingsRegistrySource> sources) {
        sessionSources = List.copyOf(sources);
    }

    public void clear() {
        installationSources.clear();
        sessionSources = List.of();
    }

    public List<TianshuSettingsRegistrySource> sources() {
        List<TianshuSettingsRegistrySource> snapshot = new ArrayList<>(installationSources);
        snapshot.addAll(sessionSources);
        return List.copyOf(snapshot);
    }

    @Override
    public void contribute(TianshuSettingsRegistry registry, ModuleSettingsContext context) {
        List<TianshuSettingsRegistrySource> snapshot = sources();
        if (snapshot.isEmpty()) {
            return;
        }
        new CompositeSettingsRegistrySource(snapshot, logs).contribute(registry, context);
    }
}
