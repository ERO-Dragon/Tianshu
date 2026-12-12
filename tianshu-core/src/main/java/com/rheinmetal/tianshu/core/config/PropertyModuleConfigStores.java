package com.rheinmetal.tianshu.core.config;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.api.config.ModuleConfigStore;
import com.rheinmetal.tianshu.api.config.ModuleConfigStores;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Creates one store per module id under a single directory.
 *
 * <p>Callers never see a file path: a module asks for its id and gets its settings. That keeps path
 * layout a kernel decision while the keys stay a module decision.</p>
 */
public final class PropertyModuleConfigStores implements ModuleConfigStores {

    // File names must also work on Windows when a game directory is moved between platforms.
    private static final Pattern INVALID_FILENAME = Pattern.compile("[\\p{Cntrl}<>:\"/\\\\|?*]");
    private static final Pattern DEVICE_NAME = Pattern.compile(
            "(?i)(?:con|prn|aux|nul|conin\\$|conout\\$|(?:com|lpt)[1-9¹²³]) *(?:\\..*)?");

    private final Path moduleDirectory;
    private final LogSink logs;
    private final Map<String, PropertyModuleConfigStore> stores = new HashMap<>();
    private final Map<String, String> fileOwners = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

    public PropertyModuleConfigStores(Path moduleDirectory, LogSink logs) {
        this.moduleDirectory = Objects.requireNonNull(moduleDirectory, "moduleDirectory")
                .toAbsolutePath()
                .normalize();
        this.logs = logs;
    }

    @Override
    public synchronized ModuleConfigStore forModule(String moduleId) {
        PropertyModuleConfigStore existing = stores.get(moduleId);
        return existing != null ? existing : forModule(moduleId, moduleId);
    }

    @Override
    public synchronized ModuleConfigStore forModule(String moduleId, String storageName) {
        if (moduleId == null || moduleId.isBlank()) {
            throw new IllegalArgumentException("moduleId must not be blank");
        }
        if (storageName == null || storageName.isBlank() || storageName.equals(".") || storageName.equals("..")
                || INVALID_FILENAME.matcher(storageName).find() || DEVICE_NAME.matcher(storageName).matches()) {
            throw new IllegalArgumentException("Expected a portable config file name: " + storageName);
        }
        String filename = storageName + ".properties";
        PropertyModuleConfigStore existing = stores.get(moduleId);
        if (existing != null) {
            if (!filename.equalsIgnoreCase(existing.file().getFileName().toString())) {
                throw new IllegalStateException("Config file already selected for " + moduleId + ": " + existing.file());
            }
            return existing;
        }
        String owner = fileOwners.get(filename);
        if (owner != null) {
            throw new IllegalStateException("Config file " + filename + " already belongs to " + owner);
        }
        PropertyModuleConfigStore store = new PropertyModuleConfigStore(moduleDirectory.resolve(filename), logs);
        stores.put(moduleId, store);
        fileOwners.put(filename, moduleId);
        return store;
    }

    @Override
    public Path moduleDirectory() {
        return moduleDirectory;
    }
}
