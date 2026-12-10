package io.github.achulaprasanna.agentic.system;

import static java.nio.file.StandardWatchEventKinds.ENTRY_CREATE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_DELETE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY;
import static java.nio.file.StandardWatchEventKinds.OVERFLOW;

import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Watches the override directory ({@code agents/}, {@code prompts/}, {@code skills/} and their sub-folders) with the
 * JDK {@link WatchService} and calls {@code reload} once the files have been quiet for the debounce interval, so an
 * editor's burst of writes (or copying a skill folder) causes one reload. Folders created later are watched too.
 *
 * <p>The JDK's {@code WatchService} is native on Linux and Windows; on some platforms (e.g. macOS) it polls, so a
 * reload can start a few seconds after the edit.
 */
public class DefinitionWatcher implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(DefinitionWatcher.class);

    private final Path root;
    private final Duration debounce;
    private final Runnable reload;
    private final WatchService watchService;
    private final ScheduledExecutorService scheduler;
    private final Thread thread;
    private ScheduledFuture<?> pending;

    public DefinitionWatcher(Path root, Duration debounce, Runnable reload) throws IOException {
        this.root = root;
        this.debounce = debounce;
        this.reload = reload;
        this.watchService = root.getFileSystem().newWatchService();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "agentic-reload"));
        registerTree(root);
        this.thread = daemon(this::run, "agentic-watch");
        thread.start();
        LOG.info("Watching {} for agent, prompt and skill changes (debounce {} ms)", root, debounce.toMillis());
    }

    private void run() {
        while (!Thread.currentThread().isInterrupted()) {
            WatchKey key;
            try {
                key = watchService.take();
            } catch (InterruptedException | ClosedWatchServiceException e) {
                return;
            }
            Path dir = (Path) key.watchable();
            for (WatchEvent<?> event : key.pollEvents()) {
                if (event.kind() == ENTRY_CREATE && event.context() instanceof Path name) {
                    Path created = dir.resolve(name);
                    if (Files.isDirectory(created)) {
                        registerTree(created);
                    }
                }
            }
            key.reset();
            scheduleReload();
        }
    }

    /** Restarts the quiet period; the reload runs once no change has been seen for {@code debounce}. */
    synchronized void scheduleReload() {
        if (pending != null) {
            pending.cancel(false);
        }
        pending = scheduler.schedule(() -> {
            try {
                reload.run();
            } catch (RuntimeException e) {
                LOG.error("Agent reload failed", e);
            }
        }, debounce.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void registerTree(Path dir) {
        try (Stream<Path> dirs = Files.walk(dir)) {
            for (Path d : dirs.filter(Files::isDirectory).toList()) {
                d.register(watchService, ENTRY_CREATE, ENTRY_MODIFY, ENTRY_DELETE, OVERFLOW);
            }
        } catch (IOException | ClosedWatchServiceException e) {
            LOG.warn("Cannot watch {} for changes: {}", dir, e.toString());
        }
    }

    public Path root() {
        return root;
    }

    @Override
    public void close() {
        thread.interrupt();
        scheduler.shutdownNow();
        try {
            watchService.close();
        } catch (IOException e) {
            LOG.debug("Closing the watch service failed", e);
        }
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }
}
