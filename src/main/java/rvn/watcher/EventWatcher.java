package rvn.watcher;
import rvn.config.Config;
import rvn.project.Project;
import rvn.project.NVV;
import rvn.build.BuildIt;
import rvn.Startable;
import rvn.Rvn;
import rvn.Globals;
import rvn.util.Ansi;

import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import static java.nio.file.StandardWatchEventKinds.ENTRY_CREATE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_DELETE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY;
import static java.nio.file.StandardWatchEventKinds.OVERFLOW;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import static rvn.util.Ansi.ANSI_CYAN;
import static rvn.util.Ansi.ANSI_GREEN;
import static rvn.util.Ansi.ANSI_PURPLE;
import static rvn.util.Ansi.ANSI_RED;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.util.Ansi.ANSI_YELLOW;
import static rvn.Globals.buildArtifact;
import static rvn.Globals.config;
import static rvn.Globals.hashConfig;
import static rvn.Rvn.lockFileName;

/**
 *
 * @author wozza
 */
public class EventWatcher extends Thread implements Startable {

    private Logger log = LoggerFactory.getLogger(this.getClass());

    private static EventWatcher instance;

    static {
        instance = new EventWatcher();
    }

    public static EventWatcher getInstance() {
        return instance;
    }
    private final BuildIt buildIt;
    private final Project project;

    public EventWatcher() {
        this.buildIt = Rvn.getBuildIt();
        this.project = Rvn.getProject();
    }

    @Override
    public void run() {

        Map<Path, WatchEvent.Kind> events = new HashMap<>();
        long lastEvent = System.currentTimeMillis();

        log.info("watching for changes");
        while (this.isAlive()) {
            try {
                Thread.currentThread().sleep(200l);
            } catch (InterruptedException ex) {
                LoggerFactory.getLogger(EventWatcher.class).error(null, ex);
            }
            Thread.yield();

            if (System.currentTimeMillis() - lastEvent >= 400 && events.size() > 0) {
                System.err.print('.');

                events.entrySet().forEach(e -> processEvent(e.getKey(), e.getValue()));

                events.clear();

                Rvn.getProject().updateIndex();
            }
            //log.fine(String.format("waiting.."));

            WatchKey key;

            try {
                key = Rvn.getPathWatcher().watcher.poll(500, TimeUnit.MILLISECONDS);
                if (key == null) {
                    Thread.yield();
                    continue;
                }
                lastEvent = System.currentTimeMillis();
            } catch (InterruptedException x) {
                continue;
            }

            try {
                for (WatchEvent<?> event : key.pollEvents()) {
                    events.put(this.resolve(event, key), event.kind());
                }

            } catch (Throwable ex) {
                LoggerFactory.getLogger(Rvn.class).error("{}", ex.getMessage(), ex);
            } finally {

                boolean valid = key.reset();
                if (!valid) {
                }
            }
        }

        log.info("outrun");
        Thread.dumpStack();
    }

    public NVV processChangeImmediatley(NVV nvv) {
        processChange(nvv, buildArtifact.get(nvv), true);
        return nvv;
    }

    public NVV processChange(NVV nvv) {

        processChange(nvv, buildArtifact.get(nvv), false);
        return nvv;
    }

    public NVV processChange(NVV nvv, boolean immediate) {
        processChange(nvv, buildArtifact.get(nvv), immediate);
        return nvv;
    }

    public void processChange(NVV nvv, Path path, boolean immediate) {
        log.info(
                "changed " + ANSI_CYAN + "{}" + ANSI_PURPLE + " {}" + ANSI_YELLOW + " {}" + ANSI_RESET,
                nvv, path, LocalTime.now());

        boolean updated = false;
        if (path != null) {
            // keep the per-file fingerprint (path:size:mtime) fresh
            updated = Rvn.getHasher().update(path);
        }
        if (updated) {
            log.trace("file fingerprint changed {}", path);
        }

        if (!immediate && Config.getConfig(nvv).ignore) {
            log.info(
                    "ignored " + ANSI_CYAN + "{}" + ANSI_PURPLE + " {}" + ANSI_RESET,
                    nvv, path);
            return;
        }
        if (immediate) {
            // explicit builds bypass the pre-build hash check in BuildIt.doBuild
            Globals.forceBuilds.add(nvv);
        }
        // recompute the project hash (path:size:mtime of every watched file)
        // and compare against the stored value from the last successful build
        log.debug("processChange gate {} immediate {} updated {} projectHashChanged {}", nvv, immediate, updated, Rvn.getHasher().projectHashChanged(nvv));
        if (immediate || Rvn.getHasher().projectHashChanged(nvv)) {
            buildIt.scheduleFuture(nvv, immediate);
        } else {
            log.debug("no project hash change {}", nvv);
        }
    }

    private Path resolve(WatchEvent<?> event, WatchKey key) {
        WatchEvent.Kind<?> kind = event.kind();

        if (kind == OVERFLOW) {
            return null;
        }

        WatchEvent<Path> ev = (WatchEvent<Path>) event;
        Path filename = ev.context();

        if (!Rvn.getPathWatcher().keyPath.containsKey(key)) {
            return null;
        }
        Path child = Rvn.getPathWatcher().keyPath.get(key).resolve(filename);
        return child;
    }

    private synchronized void processEvent(Path child, WatchEvent.Kind<?> kind) {
        try {

            if (!Rvn.getPathWatcher().matchFiles(child)) {
                return;
            }

            if (log.isDebugEnabled()) {
                log.debug("kind {} {} ", kind, child);
            }
            if (child == null) {
                return;
            }

            if (child.equals(hashConfig)) {
                return;
            }

            if (child.endsWith(lockFileName)) {
                return;
            }

            if (child.equals(config) || Rvn.getConfigFactory().isConfigFile(child)) {
                if (kind == ENTRY_DELETE) {
                    Rvn.getConfigFactory().removeConfiguration(child);
                } else {
                    try {
                        log.info(ANSI_RED + "config changed " + ANSI_GREEN + "{}" + ANSI_RESET, child);
                        Rvn.getConfigFactory().reloadConfiguration(child);
                    } catch (Throwable ex) {
                        log.error("{}", ex.getMessage(), ex);
                    }
                }
                return;
            }

            if (kind == ENTRY_DELETE) {
                Optional<WatchKey> cancelKey = Rvn.getPathWatcher().keyPath.entrySet().stream()
                        .filter(e -> child.equals(e.getValue())).map(e -> e.getKey()).findFirst();
                if (cancelKey.isPresent()) {
                    cancelKey.get().cancel();
                }
                NVV nvv = Globals.buildPaths.get(child);
                if (nvv != null) {
                    Globals.buildArtifact.remove(nvv);
                    Globals.buildPaths.remove(child);
                    log.info("deleted {} from build", nvv);
                } else {
                    // deleting a watched file invalidates that project's combined
                    // hash - reschedule the owning project so it is rebuilt and
                    // the new hash recorded on success
                    NVV owner = project.projectFor(child);
                    if (owner != null) {
                        log.info("deleted {} - rebuilding {}", child, owner);
                        buildIt.scheduleFuture(owner, false);
                    }
                }

            } else if (kind == ENTRY_CREATE) {
                Rvn.getPathWatcher().registerPath(child);
                Rvn.getProject().updateIndex();
            } else if (kind == ENTRY_MODIFY) {
                Rvn.getProject().processPath(child);
            }

        } catch (AccessDeniedException ex) {
            log.info("{}", ex.getMessage());
        } catch (NoSuchFileException ex) {
            log.info("{}", ex.getMessage());
        } catch (Exception ex) {
            log.error("{}", ex.getMessage(), ex);
        }
    }

}
