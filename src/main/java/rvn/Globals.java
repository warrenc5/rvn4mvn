package rvn;
import rvn.project.NVV;
import rvn.repo.ProxyServer;
import rvn.config.Config;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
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
    public static Set<String> repositories;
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


    public static NVV lastNvv;
    public static Path lastFile;
    public static Path lastChangeFile;

    public static Config config;

    public static final String userHome = System.getProperty("user.home");
    public static final String lockFileName = ".lock.rvn";
    public static Path hashConfig = Paths.get(userHome + File.separator + ".m2" + File.separator + "rvn.hashes");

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
        parent = new LinkedHashMap<>(parent);
    }

    public static void init() {
        configs = new ConcurrentSkipListSet<>();
        baseConfig = new HashMap<>();
        agProjects = new HashSet<>();
        properties = new HashMap<>();
        locations = new ConcurrentSkipListSet<>();
        repositories = new ConcurrentSkipListSet<>();
        projects = new HashMap<>();
        parent = new HashMap<>();
        buildArtifact = new LinkedHashMap<>();
        //repoArtifact = new LinkedHashMap<>();
        repoArtifact = new ConcurrentSkipListMap<NVV, Path>();
        buildIndex = new ArrayList<>();
        buildPaths = new LinkedHashMap<>();
        toBuild = new CopyOnWriteArrayList<>();
        lastBuild = new HashMap<>();
        lastUpdate = new HashMap<>();

        processMap = new LinkedHashMap<>();
        previousCmdIdx = new HashMap<>();
        failMap = new LinkedHashMap<>();
        futureMap = new ConcurrentHashMap<>();

        lastCommand = new HashMap<>();
        paths = new ArrayList<>();
        logs = new ArrayList<>();
        thenFinished = Instant.now();
        thenStarted = Instant.now();
        history = new HashMap<>();
    }

}
