package rvn;
import rvn.project.NVV;
import rvn.repo.ProxyServer;
import rvn.config.Config;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentNavigableMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;

/**
 *
 * @author wozza
 */
public class Globals {

    public static Set<String> locations;
    /** directory arguments passed on the command line - when non empty these override the config locations */
    public static Set<String> cliLocations;
    public static Set<String> repositories;
    /** lock files created by in-flight builds this run - cleaned up on shutdown */
    public static Set<Path> lockFiles;
    /** remote repository root -> local repository directory, used by the proxy to serve artifacts locally */
    public static Map<String, Path> repositoryRedirects;
    /** when true, any repository URL falls back to searching the configured repositories paths */
    public static boolean repositoryWildcardFallback;
    public static List<Path> paths;
    public static List<NVV> buildIndex;
    public static List<NVV> index;
    public static List<NVV> toBuild;
    public static Map<Path, NVV> buildPaths;
    public static List<String> configFileNames = new ArrayList<>(Arrays.asList(new String[]{".rvn", ".rvn.json"}));

    public static Map<NVV, FileTime> lastBuild;
    public static Map<NVV, FileTime> lastUpdate;

    public static Map<NVV, Set<NVV>> projects;
    public static Map<NVV, NVV> parent;

    public static Map<NVV, Map<String, String>> properties;

    public static Map<NVV, Path> buildArtifact;
    public static Map<NVV, Path> repoArtifact;
    public static Set<NVV> agProjects;
    public static Map<Path, Config> baseConfig;

    public static Map<Path, NVV> repoPaths;
    public static Map<NVV, Path> failMap; //TODO store fail for each command
    public static List<Path> logs;
    public static Map<Path, Process> processMap;
    public static Map<NVV, Future> futureMap;
    public static Map<Integer, String> previousCmdIdx;
    /** builds requested explicitly (immediate or manual commands) - bypass the pre-build hash check */
    public static Set<NVV> forceBuilds;


    public static NVV lastNvv;
    public static Path lastFile;
    public static Path lastChangeFile;

    public static Config config;

    public static final String userHome = System.getProperty("user.home");
    public static final String lockFileName = ".lock.rvn";
    /** when this Rvn run started - locks older than this are stale */
    public static final Instant startTime = Instant.now();
    public static Path hashConfig = Paths.get(userHome + File.separator + ".m2" + File.separator + "rvn.hashes");
    /** persisted fail map - survives restarts so failures from previous runs remain visible */
    public static Path failFile = Paths.get(userHome + File.separator + ".m2" + File.separator + "rvn.fail");

    public static Instant thenFinished = null; //TODO use map for concurrent builds
    public static Instant thenStarted = null;
    public static Map<LocalDateTime, String> history = null;

    public static Map<NVV, String> lastCommand;
    public static Set<Path> configs;
    public static final String INVERSE = "!";
    public static ProxyServer ps;

    static {
        init();
    }

    public static void rehash() {
        buildArtifact = new ConcurrentSkipListMap<NVV, Path>(buildArtifact); // FIXME: was LinkedHashMap<>
        repoArtifact = new ConcurrentSkipListMap<NVV, Path>(repoArtifact);
        projects = new ConcurrentHashMap<>(projects);
        parent = Collections.synchronizedMap(new LinkedHashMap<>(parent));
    }

    /**
     * Persist the fail map to ~/.m2/rvn.fail. Keys are coordinate component
     * lists rather than NVVs themselves - the live NVVs drag their whole
     * dependency graph (deps, parents) into the serialization. Only the
     * current project set is persisted (stale entries for removed projects
     * are dropped) and saveFails=false selectively disables persistent fail
     * storage for a config context.
     */
    public static synchronized void saveFailMap() {
        if (failMap == null) {
            return;
        }
        try {
            Map<List<String>, String> snapshot = new LinkedHashMap<>();
            buildArtifact.keySet().stream()
                    .filter(nvv -> failMap.get(nvv) != null)
                    .filter(nvv -> Config.of(nvv).saveFails)
                    .forEach(nvv -> snapshot.put(Arrays.asList(nvv.vendor, nvv.name, nvv.version, nvv.classifier), failMap.get(nvv).toString()));
            try (FileOutputStream fos = new FileOutputStream(failFile.toFile());
                    ObjectOutputStream oos = new ObjectOutputStream(fos)) {
                oos.writeObject(snapshot);
                fos.flush();
            }
        } catch (IOException x) {
            System.err.println("saving fail map " + failFile + " - " + x.getMessage());
        }
    }

    /** load the persisted fail map from a previous run - merged into the live map */
    @SuppressWarnings("unchecked")
    public static synchronized void loadFailMap() {
        if (failMap == null || !Files.exists(failFile)) {
            return;
        }
        try (FileInputStream fis = new FileInputStream(failFile.toFile());
                ObjectInputStream ois = new ObjectInputStream(fis)) {
            Map<List<String>, String> persisted = (Map<List<String>, String>) ois.readObject();
            persisted.forEach((coords, path) -> {
                if (coords != null && coords.size() >= 2) {
                    NVV nvv = new NVV(coords.get(1), coords.get(0), coords.get(2));
                    nvv.classifier = coords.size() > 3 ? coords.get(3) : null;
                    failMap.put(nvv, path == null ? null : Paths.get(path));
                }
            });
            System.err.println("loaded fail map " + failFile + " " + persisted.size() + " entries");
        } catch (IOException | ClassNotFoundException x) {
            System.err.println("reading fail map " + failFile + " - " + x.getMessage());
        }
    }

    public static void init() {
        configs = new ConcurrentSkipListSet<>();
        baseConfig = new ConcurrentHashMap<>();
        agProjects = new ConcurrentSkipListSet<>();
        properties = new ConcurrentHashMap<>();
        locations = new ConcurrentSkipListSet<>();
        cliLocations = new ConcurrentSkipListSet<>();
        repositories = new ConcurrentSkipListSet<>();
        repositoryRedirects = new ConcurrentHashMap<>();
        repositoryWildcardFallback = false;
        projects = new ConcurrentHashMap<>();
        parent = Collections.synchronizedMap(new LinkedHashMap<>());
        buildArtifact = new ConcurrentSkipListMap<>();
        repoArtifact = new ConcurrentSkipListMap<NVV, Path>();
        buildIndex = new CopyOnWriteArrayList<>();
        index = new CopyOnWriteArrayList<>();
        buildPaths = new ConcurrentHashMap<>();
        toBuild = new CopyOnWriteArrayList<>();
        lastBuild = new ConcurrentHashMap<>();
        lastUpdate = new ConcurrentHashMap<>();

        processMap = new ConcurrentHashMap<>();
        lockFiles = new ConcurrentSkipListSet<>();
        previousCmdIdx = new ConcurrentHashMap<>();
        // insertion ordered - dumpFirstFail takes the first entry; writes happen
        // from multiple build threads so guard put/remove (iteration sites must
        // synchronize on the map themselves)
        failMap = Collections.synchronizedMap(new LinkedHashMap<>());
        futureMap = new ConcurrentHashMap<>();
        forceBuilds = ConcurrentHashMap.newKeySet();

        lastCommand = new ConcurrentHashMap<>();
        paths = new CopyOnWriteArrayList<>();
        logs = new CopyOnWriteArrayList<>();
        thenFinished = Instant.now();
        thenStarted = Instant.now();
        history = new ConcurrentHashMap<>();
        Runtime.getRuntime().addShutdownHook(new Thread(Globals::cleanupBuilds, "rvn-build-cleanup"));
    }

    /**
     * On JVM shutdown destroy any in-flight build processes and delete their
     * .lock.rvn files so aborted builds (q, EOF, exit) don't leave locks
     * behind. Kill -9 can't be trapped - those are swept by the stale lock
     * removal on the next start up.
     */
    private static void cleanupBuilds() {
        if (lockFiles != null) {
            for (Path lockFile : lockFiles) {
                try {
                    if (Files.deleteIfExists(lockFile)) {
                        System.err.println("removed lock file " + lockFile);
                    }
                } catch (IOException x) {
                    System.err.println("deleting lock " + lockFile + " - " + x.getMessage());
                }
            }
            lockFiles.clear();
        }
        if (processMap != null) {
            try {
                processMap.forEach((projectPath, p) -> {
                    try {
                        if (p != null && p.isAlive()) {
                            p.descendants().forEach(ProcessHandle::destroyForcibly);
                            p.destroyForcibly();
                        }
                    } catch (Exception x) {
                        System.err.println("destroying build process - " + x.getMessage());
                    }
                });
            } catch (Exception x) {
                // processMap may be mutated concurrently while builds shut down
            }
        }
    }

}
