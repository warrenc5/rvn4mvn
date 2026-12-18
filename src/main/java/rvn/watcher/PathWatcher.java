package rvn.watcher;
import rvn.project.NVV;
import rvn.util.Util;
import rvn.config.ConfigFactory;
import rvn.config.Config;
import rvn.Startable;
import rvn.Rvn;
import rvn.Globals;
import rvn.util.Ansi;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import static java.nio.file.StandardWatchEventKinds.ENTRY_CREATE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_DELETE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY;
import static java.nio.file.StandardWatchEventKinds.OVERFLOW;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;
import static java.util.stream.Collectors.toList;
import java.util.stream.Stream;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.xpath.XPathExpressionException;
import org.xml.sax.SAXException;
import static rvn.util.Ansi.ANSI_PURPLE;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.util.Ansi.ANSI_WHITE;
import static rvn.util.Util.prettyDuration;
import static rvn.Globals.buildArtifact;
import static rvn.Globals.buildIndex;
import static rvn.Globals.buildPaths;
import static rvn.Globals.lastBuild;
import static rvn.Globals.lastUpdate;
import static rvn.Globals.locations;
import static rvn.Globals.paths;
import static rvn.Globals.projects;
import static rvn.Globals.rehash;
import static rvn.Globals.thenFinished;
import static rvn.Globals.toBuild;

/**
 *
 * @author wozza
 */
public class PathWatcher extends Thread implements Startable {

    private Logger log = LoggerFactory.getLogger(this.getClass());
    private static Logger slog = LoggerFactory.getLogger(Rvn.class);

    int depth = 0;
    int maxDepth = 20;
    int lastDepth = 0;

    public static Set<WatchKey> keys;
    public Map<WatchKey, Path> keyPath;

    public final WatchService watcher;

    private static PathWatcher instance;

    static {
        try {
            instance = new PathWatcher();
        } catch (IOException ex) {
            LoggerFactory.getLogger(PathWatcher.class).error(null, ex);
        }
    }

    public static PathWatcher getInstance() {
        return instance;
    }

    private final ConfigFactory configFactory;

    public PathWatcher() throws IOException {
        watcher = FileSystems.getDefault().newWatchService();
        configFactory = Rvn.getConfigFactory();
        keyPath = new ConcurrentHashMap<>();
        keys = new HashSet<>(locations.size());
    }

    ThreadLocal<Boolean> warn = new ThreadLocal<Boolean>();

    public Optional<FileTime> watchRecursively(Path dir) {

        try {
            Thread.currentThread().yield();
        } catch (Exception x) {
        }

        depth++;
        if (depth > maxDepth && depth > lastDepth) {
            log.warn("{} is {} deep", dir, depth);
        } else {
        }
        Instant then = null;
        then = Instant.now();

        lastDepth = depth;

        if (depth >= 1) { //FIXME: only display timings for ??
            then = Instant.now();
        }

        Config config = Config.getConfig(dir);
        List<LinkOption> option = new ArrayList<>();
        LinkOption[] linkOptions = new LinkOption[option.size()];

        if (!config.followLinks) {
            if (depth == 1) {
                log.trace("not following links in {}", dir);
            }
            option.add(LinkOption.NOFOLLOW_LINKS);
        } else {
            //if (depth == 1) {
            // log.info("following links in " + dir);
            //}
        }

        warn.set(false);

        watch(dir);
        try (Stream<Path> stream = Files.list(dir)) {
            //log.warning(dir + " " + stream.collect(toList()).toString());
            //Stream<Path> stream2 = Files.list(dir);
            // Files.isDirectory follows symlinks - a link to a file (or broken
            // link) must not be recursed into; links are only followed when the
            // context config has followLinks: true
            stream.filter(child -> !(Files.isSymbolicLink(child) && !config.followLinks)
                    && Files.isDirectory(child) && matchDirectories(child) && !Config.isExcludedLocation(child)).map(child -> {
                if (Files.isSymbolicLink(child)) {// && !option.isEmpty()) {
                    log.warn("dir links {}  in {} use followLinks: true to follow", child, dir);
                    warn.set(true);
                }
                try {
                    return child.toRealPath(option.toArray(linkOptions));
                } catch (IOException ex) {
                    LoggerFactory.getLogger(PathWatcher.class).error(null, ex);
                } finally {

                }
                return child;
            }).forEach(this::watchRecursively);
        } catch (IOException ex) {
            log.info("recurse failed {} {}", ex.getClass().getName(), ex.getMessage());
        } finally {

            if (warn.get()) {
                log.warn("not following links in {} use followLinks: true in config", dir);
            }

            if (depth > 1) {
                Duration between = Duration.between(then, Instant.now());
                log.trace("scanned {} depth {} in {}", dir, depth, between);
            }

            depth--;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.map(child -> {
                try {
                    return Files.getLastModifiedTime(child, linkOptions);
                } catch (IOException x) {
                    Util.log(log, x);
                    return FileTime.fromMillis(0);
                }
            }).max(FileTime::compareTo);
        } catch (IOException ex) {
            log.info("recurse failed {} {}", ex.getClass().getName(), ex.getMessage());
        }
        return null;
    }

    public void watch(File dir) {
        watch(Path.of(dir.toURI()));
    }

    public void watch(Path dir) {

        try {
            WatchKey key = dir.register(watcher, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY);
            if (keys.contains(key)) {
                log.trace("key exisits {} {}", dir, key);
            } else {
                log.trace("key add {} {}", dir, key);
            }
            keys.add(key);
            Path old = keyPath.put(key, dir);
            if (old != null) {
                log.trace("was old {} {}", old, dir);
            }
            log.debug("watching {} {}", dir, key.hashCode());
        } catch (IOException x) {
            Util.log(log, x);
        }
    }

    @Override
    public void run() {
        try {
            scan(Globals.locations);
        } catch (IOException ex) {
            Util.log(log, ex);
        }
    }

    public void scan(Set<String> locations) throws IOException {
        if (log.isTraceEnabled()) {
            // don't dump the whole array when it is huge
            String dump = locations.size() <= 20 ? locations.toString().replace(',', '\n')
                    : locations.size() + " locations: " + locations.stream().limit(20).collect(java.util.stream.Collectors.joining(", ", "[", ", ...]"));
            log.trace("locations :{}", dump);
        }
        locations.stream().forEach(configFactory::findConfiguration);
        if (!log.isDebugEnabled()) {
            log.info("searching for config");
        }

        locations.stream().map(Paths::get).forEach(this::watch);
        locations.stream().forEach(this::registerPath);
        if (!log.isDebugEnabled()) {
            log.info("watching projects");
        }

        log.debug("buildSet :{}", buildPaths.toString().replace(',', '\n'));
        ArrayList watchSet;
        watchSet = new ArrayList(this.keyPath.values());
        Collections.sort(watchSet);
        log.debug("watchSet :{}", watchSet.toString().replace(',', '\n'));

        this.rebuildIndex();

        Rvn.getHasher().writeHashes();

        synchronized (this) {
            Rvn.getProject().resolve();
        }

        rehash();

        Rvn.getBuildIt().calculateToBuild();
        if (Globals.ps != null) {
            List<Pattern> collect = Globals.buildIndex.stream()
                    .map(nvv -> nvv.getRepositoryPath())
                    .distinct()
                    .map(p -> Pattern.compile(p))
                    .collect(toList());

            Globals.ps.updateBlockedUrl(collect);
        }

        watchSummary();
    }

    private void rebuildIndex() {
        List<NVV> index = buildArtifact.keySet().stream().collect(Collectors.toList());

        Collections.sort(index, (NVV o1, NVV o2) -> o1.compareTo(o2));

        index.stream()
                .filter(nvv -> !buildIndex.contains(nvv))
                .forEach(nvv -> buildIndex.add(nvv));
    }

    public void registerPath(String uri) {
        Path dir = Paths.get(uri);
        log.debug(ANSI_WHITE + "watching {}" + ANSI_RESET, dir);
        registerPath(dir);
    }

    public void registerPath(final Path path) {
        log.trace("register path {}", path.toAbsolutePath());
        if (Config.isExcludedLocation(path)) {
            log.trace("excluded location {}", path);
            return;
        }
        try {
            log.trace("{}", path);
            // Files.isDirectory follows symlinks by default - only follow them
            // when the context config for the path has followLinks: true,
            // otherwise skip the link entirely
            if (Files.isSymbolicLink(path)) {
                Config config = Config.getConfig(path);
                if (config == null || !config.followLinks) {
                    log.trace("skipping link {} - followLinks not set", path);
                    return;
                }
            }
            if (Files.isDirectory(path)) {
                if (path.endsWith("repository")) {
                    Rvn.getBuildIt().executor.submit(new Runnable() {

                        public void run() {
                            try (Stream<Path> stream = Files.list(path)) {
                                stream.sorted().filter(child -> matchSafe(child)).forEach(PathWatcher.this::registerPath);
                            } catch (IOException ex) {
                                log.info("register failed2 {} {} {}", path, ex.getClass().getName(), ex.getMessage());
                            }
                        }
                    });
                } else {
                    log.trace("non repo path {}", path);
                }
                try (Stream<Path> stream = Files.list(path)) {
                    stream.sorted().filter(child -> matchSafe(child)).forEach(PathWatcher.this::registerPath);
                }

            } else if (path.toFile().toString().endsWith(".pom")) {
                Optional<FileTime> lastest = this.watchRecursively(path.getParent().getParent()); // watch all versions

                Optional<NVV> oNvv = Rvn.getProject().processPom(path);
                if (oNvv.isPresent() && lastest.isPresent()) {
                    lastBuild.put(oNvv.get(), lastest.get());
                }
            } else if (path.endsWith("pom.xml")) {
                log.debug("pom {}", ANSI_WHITE + path + ANSI_RESET);
                Optional<NVV> oNvv = Rvn.getProject().processPom(path);
                if (oNvv.isPresent()) {
                    Path parent = path.getParent();
                    log.debug("parent path {}", parent);
                    Optional<FileTime> lastest = this.watchRecursively(parent);
                    lastUpdate.put(oNvv.get(), lastest.get());
                } else {
                    // logger.warning(String.format(ANSI_WHITE + "failed %1$s" + ANSI_RESET, path));
                }
            } else {

                //TODO filter
                paths.add(path);
            }
        } catch (IOException | SAXException | XPathExpressionException | ParserConfigurationException ex) {
            log.info("register failed3 {} {} {}", path, ex.getClass().getName(), ex.getMessage());
        }
    }

    public void watchSummary() {
        Duration duration = Duration.between(thenFinished, Instant.now());
        log.info("configfiles in use are : " + ANSI_PURPLE + "{}" + ANSI_RESET, Globals.configs);
        log.info(ANSI_WHITE + "watching {} projects, {} builds, {} are out of date,  {} keys - all in {}" + ANSI_RESET,
                projects.size(), buildPaths.size(), toBuild.size(), keys.size(), prettyDuration(duration));
    }

    private Path resolve(WatchEvent<?> event, WatchKey key) {
        WatchEvent.Kind<?> kind = event.kind();

        if (kind == OVERFLOW) {
            return null;
        }

        WatchEvent<Path> ev = (WatchEvent<Path>) event;
        Path filename = ev.context();

        if (!keyPath.containsKey(key)) {
            return null;
        }
        Path child = keyPath.get(key).resolve(filename);
        return child;
    }

    private boolean matchDirectories(Path path, Config config) {
        boolean match = this.matchDirectories(path, new HashSet(config.matchDirIncludes), new HashSet(config.matchDirExcludes));
        return match;
    }

    public boolean matchDirectories(Path path) {
        // additive includes/excludes from every config in the path hierarchy
        Set<String> matchIncludes = new HashSet<>();
        Set<String> matchExcludes = new HashSet<>();
        Config.configsFor(path).forEach(config -> {
            if (config.matchDirIncludes != null) {
                matchIncludes.addAll(config.matchDirIncludes);
            }
            if (config.matchDirExcludes != null) {
                matchExcludes.addAll(config.matchDirExcludes);
            }
        });

        return this.matchDirectories(path, matchIncludes, matchExcludes);
    }

    private boolean matchDirectories(Path path, Set<String> matchIncludes, Set<String> matchExcludes) {
        boolean matchInclude = matchIncludes.isEmpty()
                || matchIncludes.stream().filter(s -> this.matchSafe(path, s)).findFirst().isPresent(); // empty includes means no constraint
        boolean matchExclude = matchExcludes.stream().filter(s -> this.matchSafe(path, s)).findFirst().isPresent(); // FIXME: absolutely
        log.trace("{} {} {}", path, matchInclude, matchExclude);

        return matchInclude && !matchExclude;
    }

    public boolean matchSafe(Path child) {
        boolean match = ((Files.isDirectory(child) || Files.isSymbolicLink(child)) && matchDirectories(child))
                || (Files.isRegularFile(child) && matchFiles(child));
        if (match) {
            // slf4j TRACE maps to JUL FINEST - only log matches, at the lowest level
            log.trace("match {}", child);
        }
        return match;
    }

    private boolean matchSafe(Path path, String s) {

        try {
            return this.match(path, s);
        } catch (PatternSyntaxException pse) {
            log.warn("{} {}", pse.getMessage(), s);
        }

        return false;
    }

    public boolean match(Path path, String s) throws PatternSyntaxException {
        boolean matches = path.toAbsolutePath().toString().matches(s)
                || path.getFileName().toString().matches(s)
                || path.getFileName().toString().equalsIgnoreCase(s);
        if (matches) {
            log.trace("matches path {} {}", path, s);
        } else {
            log.trace("not matches path {} {}", path, s);
        }
        return matches;
    }

    public boolean matchFiles(Path path) {

        // additive includes/excludes from the default global config and every
        // config in the path hierarchy
        Set<String> matchFileIncludes = new HashSet<>();
        Set<String> matchFileExcludes = new HashSet<>();
        Config.configsFor(path).forEach(config -> {
            if (config.matchFileIncludes != null) {
                matchFileIncludes.addAll(config.matchFileIncludes);
            }
            if (config.matchFileExcludes != null) {
                matchFileExcludes.addAll(config.matchFileExcludes);
            }
        });

        boolean matchIncludes = Rvn.getConfigFactory().isConfigFile(path)
                || matchFileIncludes.isEmpty() || matchFileIncludes.stream().filter(s -> this.matchSafe(path, s)).findFirst().isPresent(); // FIXME: absolutely
        boolean matchExcludes = matchFileExcludes.stream().filter(s -> this.matchSafe(path, s)).findFirst().isPresent(); // FIXME: absolutely
        log.trace("{} {} {}", path, matchIncludes, matchExcludes);
        return matchIncludes && !matchExcludes;
    }

}
