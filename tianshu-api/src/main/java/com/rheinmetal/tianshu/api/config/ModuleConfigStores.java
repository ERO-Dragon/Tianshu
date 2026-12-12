package com.rheinmetal.tianshu.api.config;

import java.nio.file.Path;

/**
 * Hands each module its own {@link ModuleConfigStore}.
 *
 * <p>Keyed by module id so two modules can never overwrite each other's settings, and so the kernel
 * does not need a list of the modules that exist. {@link #moduleDirectory()} is exposed because a
 * module keeps its data next to its settings, and the kernel decides that layout, not the module.</p>
 */
public interface ModuleConfigStores {

    /** Returns the module's store, using its id as the default file stem on first access. */
    ModuleConfigStore forModule(String moduleId);

    /**
     * The store for one module, written under a file name of the module's choosing.
     *
     * <p>Choose the file stem on first access. The file-backed host appends {@code .properties}
     * and binds one file to one module for the lifetime of the registry. Further lookups by id
     * return the same store. Conflicting registrations fail before the settings are opened.
     * Hosts without named files may use the default implementation.</p>
     *
     * @param storageName a portable file stem within the module directory, unique ignoring case
     */
    default ModuleConfigStore forModule(String moduleId, String storageName) {
        return forModule(moduleId);
    }

    /** The directory that holds every module's settings and data, e.g. {@code config/Tianshu/module}. */
    Path moduleDirectory();
}
