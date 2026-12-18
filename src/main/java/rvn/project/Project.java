package rvn.project;
import rvn.Rvn;
import rvn.util.Ansi;
import static rvn.util.Ansi.ANSI_PROJECT;
import static rvn.util.Ansi.ANSI_PATH;
import rvn.Globals;
import rvn.util.Hasher;
import rvn.util.Util;
import rvn.watcher.PathWatcher;
import rvn.watcher.EventWatcher;
import rvn.config.NvvResolver;
import rvn.config.NvvMatcher;
import rvn.config.ConfigFactory;
import rvn.config.Config;
import rvn.build.BuildIt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.xpath.XPathExpressionException;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import static rvn.util.Ansi.ANSI_CYAN;
import static rvn.util.Ansi.ANSI_PURPLE;
import static rvn.util.Ansi.ANSI_RED;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.util.Ansi.ANSI_YELLOW;
import static rvn.Globals.agProjects;
import static rvn.Globals.buildArtifact;
import static rvn.Globals.buildIndex;
import static rvn.Globals.buildPaths;
import static rvn.Globals.configFileNames;
import static rvn.Globals.index;
import static rvn.Globals.parent;
import static rvn.Globals.projects;
import static rvn.Globals.properties;
import static rvn.Globals.repoArtifact;
import static rvn.Globals.toBuild;
import static rvn.util.Util.between;
import static rvn.util.Util.toStream;

/**
 * Facade for project/pom handling. Kept as the public entry point; the
 * heavy lifting lives in:
 * <ul>
 * <li>{@link PomParser} - DOM/XPath extraction from poms</li>
 * <li>{@link NvvResolver} - GAV resolution and property interpolation</li>
 * <li>{@link NvvMatcher} - coordinate pattern matching</li>
 * </ul>
 *
 * @author wozza
 */
public class Project {

    private Logger log = LoggerFactory.getLogger(this.getClass());
    private static Logger slog = LoggerFactory.getLogger(Rvn.class);

    private static Project instance;

    static {
        instance = new Project();
    }

    public static synchronized Project getInstance() {
        return instance;
    }
    private final PathWatcher pathWatcher;
    private final ConfigFactory configFactory;
    private EventWatcher eventWatcher;
    public NVV lastNvv;
    private Path lastChangeFile;
    private final BuildIt buildIt;
    private final Hasher hasher;

    private final PomParser pomParser = new PomParser();
    private final NvvResolver resolver = new NvvResolver();
    private final NvvMatcher matcher = new NvvMatcher();

    public Project() {
        this.pathWatcher = Rvn.getPathWatcher();
        this.configFactory = Rvn.getConfigFactory();
        this.eventWatcher = Rvn.getEventWatcher();
        this.buildIt = Rvn.getBuildIt();
        this.hasher = Rvn.getHasher();
    }

    private void processPathSafe(String uri) {
        try {
            processPath(uri);

        } catch (XPathExpressionException | SAXException | IOException | ParserConfigurationException ex) {
            log.error(null, ex);
        } catch (Exception ex) {
            log.error(null, ex);
        }
    }

    private void processPath(String uri)
            throws XPathExpressionException, SAXException, IOException, ParserConfigurationException, Exception {
        this.processPath(uri, false);;
    }

    public void processPath(String uri, boolean immediate) throws XPathExpressionException, SAXException, IOException, ParserConfigurationException, Exception {
        log.debug("in ->{}", uri);
        Path path = Paths.get(uri);
        processPath(path, immediate);
    }

    public void processPath(Path path)
            throws XPathExpressionException, SAXException, IOException, ParserConfigurationException, Exception {
        this.processPath(path, false);
    }

    public void processPath(Path path, boolean immediate)
            throws XPathExpressionException, SAXException, IOException, ParserConfigurationException, Exception {
        if (!Files.isRegularFile(path)) {
            return;
        }

        if (!pathWatcher.matchFiles(path)) {
            return;
        }

        boolean checkHash = path.endsWith("pom.xml") || !configFactory.isConfigFile(path);

        if (checkHash
                && !Rvn.getHasher().hashChange(path)) {
            log.debug("no hash change detected {}", path);
            return;
        }

        if (path.toString().endsWith(".pom")) {
            log.debug("no nvv: {}", path);
            Document pom = this.pomParser.loadPom(path);
            NVV nvv = this.pomParser.nvvFrom(pom).with(path);
            this.pomParser.nvvParent(nvv, pom);

            log.info("nvv: {} {}", path, nvv);
            if (matchNVV(nvv, path)) {
                buildIt.buildDeps(nvv, true);
            }
            return;
        } else if (configFileNames.contains(path.getFileName().toString())) {
            NVV nvv = findPom(path);

            if (nvv == null) {
                log.debug("no nvv: {}", path);
                return;
            } else {
                log.info("config nvv: {} {}", path, nvv);
            }
            Rvn.getConfigFactory().loadConfiguration(path);
            Rvn.getPathWatcher().watch(path.getParent());
            return;
        }

        try {
            NVV nvv = findPom(path);
            if (nvv == null) {
                log.debug("no nvv: {}", path);
                return;
            } else {
                log.info("nvv: {} {}", path, nvv);
            }

            nvv.with(path);
            if (matchNVV(nvv)) {
                lastNvv = nvv;
                if (this.lastChangeFile == null) {
                    this.lastChangeFile = path;
                }
                eventWatcher.processChange(nvv, path, immediate);
                log.info("change triggered by config: {} {} immediately: {}", path, nvv, immediate);
            } else {
                log.info("change excluded by config: {} {}", path, nvv);
            }

        } catch (Exception x) {
            log.warn("process: {} - {}", path, x.getMessage());
            x.printStackTrace();
        }
    }

    public Optional<NVV> processPom(Path path)
            throws SAXException, XPathExpressionException, IOException, ParserConfigurationException {
        Document xmlDocument = pomParser.loadPom(path);

        NVV nvv = pomParser.nvvFrom(path);
        NVV parentNvv = pomParser.nvvParent(nvv, xmlDocument);

        if (!matcher.matchNVV(nvv, path)) {
            log.trace("ignoring {}  {}", nvv, path);
            return Optional.empty();
        }
        log.trace("selected {}  {}", nvv, path);

        boolean updated = Rvn.getHasher().update(path);
        if (updated) {
            log.warn("{} already changed", nvv);
            buildIt.buildDeps(nvv, true);
        }

        //profiles? //not dependencyManagement
        NodeList nodeList = pomParser.dependencies(xmlDocument);

        Stream<Node> stream = toStream(nodeList);

        Config config = Config.getConfig(path);

        if (config.processPluginMap.getOrDefault(nvv, Globals.config.processPlugin)) {
            nodeList = pomParser.plugins(xmlDocument);
            stream = Stream.concat(stream, toStream(nodeList));
        }

        Set<NVV> deps = stream.map(n -> pomParser.processDependency(n, nvv)).filter(t -> t != null)
                .filter(nvv2 -> matcher.matchNVV(nvv2, path))
                .collect(Collectors.toSet());

        if (!java.util.Objects.isNull(parentNvv)) {
            parent.put(nvv, parentNvv);
            //deps.add(parentNvv);
        }

        nvv.deps = deps;

        NodeList modules = pomParser.modules(xmlDocument);

        if (modules.getLength() > 0) {
            log.debug("aggregator project {}", nvv);
            agProjects.add(nvv);
        }

        Map<String, String> props = pomParser.propertiesFrom((Node) xmlDocument);
        properties.put(nvv, props);
        nvv.setProperties(props);

        log.debug("tracking {} {}", nvv, path);
        projects.put(nvv, deps);

        if (path.endsWith("pom.xml")) {
            Long workingTime = Files.getLastModifiedTime(path).to(TimeUnit.SECONDS);

            Path oldPath = buildArtifact.get(nvv);
            if (oldPath != null && !Files.isSameFile(path, oldPath)) {
                Long otherTime = Files.getLastModifiedTime(oldPath).to(TimeUnit.SECONDS);
                if (workingTime > otherTime) {
                    log.warn(
                            ANSI_PURPLE + "{} " + ANSI_YELLOW + "newer than" + ANSI_PURPLE + " {}"
                            + ANSI_CYAN + " {}" + ANSI_RED + ", replacing" + ANSI_RESET,
                            path, oldPath, nvv);
                } else {
                    log.warn(
                            ANSI_PURPLE + "{} " + ANSI_YELLOW + "older than" + ANSI_PURPLE + " {}"
                            + ANSI_CYAN + " {}" + ANSI_RESET + ", ignoring",
                            path, oldPath, nvv);
                    return Optional.empty();
                }
            }

            // assign the build index number as the project is discovered so
            // the found-build lines carry it; only report the first sighting
            // at info - the watcher reprocesses the same poms later
            final boolean discovered = !buildIndex.contains(nvv);
            if (discovered) {
                buildIndex.add(nvv);
            }
            final String found = BuildStatus.listLine(nvv, path);
            if (discovered) {
                log.info(found, nvv, path);
            } else {
                log.debug(found, nvv, path);
            }
            buildArtifact.put(nvv, path);
            buildPaths.put(path, nvv);
        } else if (path.toString().endsWith(".pom")) {
            log.trace("{} ++++++++ {}", nvv, path);
            repoArtifact.put(nvv, path);
        } else {
        }

        return Optional.of(nvv);
    }

    public NVV nvvFrom(Path path)
            throws XPathExpressionException, SAXException, IOException, ParserConfigurationException {
        return pomParser.nvvFrom(path);
    }

    void resolveParents() {
        resolver.resolveParents();
    }

    public void resolve() {
        Stream<NVV> nvvs = Stream.of(
                projects.keySet().stream(),
                buildIndex.stream(),
                index.stream(),
                toBuild.stream(),
                buildArtifact.keySet().stream(),
                projects.values().stream().flatMap(s -> s.stream())).flatMap(s -> s);

        Project.this.resolve(nvvs);
    }

    public void resolve(Stream<NVV> nvvs) {
        resolver.resolve(nvvs);
    }

    public NVV resolveGAV(NVV nvv) {
        return resolver.resolveGAV(nvv);
    }

    public boolean matchNVV(String project, String match) {
        return matcher.matchNVV(project, match);
    }

    public boolean matchNVV(NVV project, String match) {
        return matcher.matchNVV(project, match);
    }

    private boolean matchNVV(NVV nvv, Path path) {
        return matcher.matchNVV(nvv, path);
    }

    public boolean matchNVV(NVV nvv) {
        return matcher.matchNVV(nvv);
    }

    public boolean matchSafe(NVV nvv, String s) {
        return matcher.matchSafe(nvv, s);
    }

    public boolean match(NVV nvv, String s) throws java.util.regex.PatternSyntaxException {
        return matcher.match(nvv, s);
    }

    public static boolean isNVV(String command) {
        return NvvMatcher.isNVV(command);
    }

    //return a project if the given project is in the dependency list of that project
    //or if that projects parent is the given project
    public Stream<NVV> projectDepends(String nvv) {
        return matcher.projectDepends(nvv);
    }

    public Stream<NVV> projectDepends(NVV nvv) {
        return matcher.projectDepends(nvv);
    }

    public boolean projectDepends(NVV nvv, String dep) {
        return matcher.projectDepends(nvv, dep);
    }

    public boolean parentDepends(NVV root, String nvv) {
        return matcher.parentDepends(root, nvv);
    }

    public static boolean isPom(Path path) {
        return PomParser.isPom(path);
    }

    private NVV findPom(Path path) throws Exception {
        // return buildPaths.get(path);
        NVV direct = buildPaths.get(path);
        if (direct != null) {
            return direct;
        }
        List<Map.Entry<Path, NVV>> base = buildPaths.entrySet().stream().filter(e -> isBasePath(e.getKey(), path))
                .collect(Collectors.toList());

        Optional<Map.Entry<Path, NVV>> nvv = base.stream().reduce((e1, e2) -> {
            return (e1 != null && e1.getKey().getNameCount() >= e2.getKey().getNameCount()) ? e1 : e2;
        });

        if (nvv.isPresent()) {
            log.info("base: {}", nvv.get());
            return nvv.get().getValue();
        } else {
            return null;
        }
        // map(e -> e.getKey()).reducefindFirst().orElseThrow(() -> new Exception("not
        // known " + path));
    }

    /** the project that owns the given file - its build path entry or nearest containing base */
    public NVV projectFor(Path path) {
        try {
            return findPom(path);
        } catch (Exception ex) {
            return null;
        }
    }

    private Path findPath(String name, String vendor, String version) {
        Path path = buildArtifact.get(new NVV(name, vendor, version));
        return path;
    }

    private boolean isBasePath(Path project, Path changed) {
        Path parent = project.getParent();
        boolean base = false;
        try {

            if (changed.toRealPath().startsWith(parent.toRealPath())) {
                base = true;
            } else if (changed.toRealPath().endsWith(parent.toRealPath())) {
                base = true;
            }

            if (base) {
                log.trace(ANSI_PURPLE + "changed {} " + ANSI_CYAN + "{} " + base + ANSI_RESET + " {}", changed.toRealPath(), parent.toRealPath(), project.toRealPath());
            }
            return base;
        } catch (Exception x) {
            return false;
        }
    }

    public NVV forProjectIndex(String s) throws Exception {
        int buildIndex = Integer.parseInt(s);
        return forProjectIndex(buildIndex);
    }

    public NVV forProjectIndex(Integer s) throws Exception {

        if (between(s, 0, buildIndex.size())) {
            NVV nvv = buildIndex.get(s);
            return nvv;
        } else {
            throw new Exception(s + " out of bounds ");
        }
    }

    public void updateIndex() {
        index = buildArtifact.keySet().stream().collect(Collectors.toList());
        Collections.sort(index, (NVV o1, NVV o2) -> o1.toString().compareTo(o2.toString()));
    }

    //have build project but artifact not in repo
    public boolean needsBuild(NVV nvv) {
        synchronized (buildArtifact) {
            Optional<Path> bPath = buildArtifact.entrySet().stream().filter(e -> e.getKey().equalsExact(nvv)).map(e -> e.getValue()).findAny();
            Optional<Path> rPath = repoArtifact.entrySet().stream().filter(e -> e.getKey().equalsExact(nvv)).map(e -> e.getValue()).findAny();

            if (bPath.isPresent() && rPath.isEmpty()) {
                log.trace("missing {} {} {}", nvv, bPath, rPath);
                return true;
            } else if (bPath.isPresent() && rPath.isPresent()) {
                return !hasher.compareHashes(bPath.get(), rPath.get());
            } else {
                return false;
            }
        }
    }

    public Optional<NVV> getProject(NVV nvv) {
        return Globals.buildIndex.stream().filter(n -> n.equals(nvv)).findFirst();
    }

    public Stream<NVV> findProjects(String dep) {
        return Globals.buildIndex.stream().filter(n -> matcher.match(n, dep));
    }

}
