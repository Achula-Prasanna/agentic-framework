package io.github.achulaprasanna.agentic.system;

import java.nio.file.Path;
import java.util.Optional;

/**
 * The hot-reload watcher, if one runs ({@code agentic.definitions.directory} set and {@code agentic.reload.enabled}
 * not {@code false}). A framework-typed bean so hosts can inject it and closing the context stops the watcher.
 */
public final class HotReload implements AutoCloseable {

    private final DefinitionWatcher watcher;

    private HotReload(DefinitionWatcher watcher) {
        this.watcher = watcher;
    }

    public static HotReload off() {
        return new HotReload(null);
    }

    public static HotReload watching(DefinitionWatcher watcher) {
        return new HotReload(watcher);
    }

    /** The watched folder, if the watcher runs. */
    public Optional<Path> watchedDirectory() {
        return Optional.ofNullable(watcher).map(DefinitionWatcher::root);
    }

    @Override
    public void close() {
        if (watcher != null) {
            watcher.close();
        }
    }
}
