package rvn.config;
import rvn.project.Project;
import rvn.project.NVV;
import rvn.watcher.PathWatcher;
import rvn.Rvn;
import rvn.Globals;
import rvn.repo.SettingsMirrors;
import rvn.util.Ansi;

import au.com.devnull.graalson.JsonObjectBindings;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.Writer;
import static java.lang.String.join;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.PathMatcher;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Scanner;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.stream.Collectors;
import static java.util.stream.Collectors.toList;
import java.util.stream.Stream;
import javax.script.Bindings;
import javax.script.ScriptException;
import static rvn.util.Ansi.ANSI_BOLD;
import static rvn.util.Ansi.ANSI_RED;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.util.Ansi.ANSI_WHITE;
import static rvn.Globals.baseConfig;
import static rvn.Globals.buildArtifact;
import static rvn.Globals.configFileNames;
import static rvn.Globals.locations;
import static rvn.Globals.repositoryRedirects;
import static rvn.Globals.repositories;
import static rvn.Globals.thenFinished;
import static rvn.Globals.thenStarted;
import static rvn.watcher.PathWatcher.keys;

/**
 *
 * @author wozza
 */
public class ConfigFactory {

    private PathWatcher pathWatcher;

    private static Rvn rvn = Rvn.getInstance();
    private static ConfigFactory instance;

    static {
        try {
            instance = new ConfigFactory();
        } catch (IOException ex) {
            LoggerFactory.getLogger(ConfigFactory.class).error(null, ex);
        }
    }

    public static synchronized ConfigFactory getInstance() {
        return instance;
    }

    private final Project project;

    public ConfigFactory() throws IOException {
        pathWatcher = new PathWatcher();
        project = Rvn.getProject();
    }

    private Logger log = LoggerFactory.getLogger(this.getClass());
    private static final Logger slog = LoggerFactory.getLogger(ConfigFactory.class);

    public List<String> optionalArray(Object v) {
        if (v instanceof List) {
            return (List<String>) v;
        }
        return Arrays.asList(new String[]{v.toString()});
    }

    /*
     * public List<String> asArray(Map v) { List<String> result = new.
     * ArrayList<>(); if (v.isArray() && !v.isEmpty()) { for (int i = 0; i <
     * v.size(); i++) { result.add((String) v.getSlot(i)); } } return result; }

     */
    public Path loadConfiguration(Path path) {
        try {
            NVV nvv = null;
            if (configFileNames.contains(path.getFileName().toString())) {
                Path pomPath = path.getParent().resolve("pom.xml");
                if (pomPath.toFile().exists()) {
                    nvv = Rvn.getProject().nvvFrom(pomPath);
                    log.debug("module configuration found for {}", nvv);
                }
            }
            this.loadConfiguration(path, nvv);
            log.debug("watching {} for config changes", path.getParent());
            pathWatcher.watch(path.getParent());
            return path;
        } catch (Exception ex) {
            LoggerFactory.getLogger(Rvn.class).error(null, ex);
            return null;
        }
    }

    public Config loadDefaultConfiguration() throws IOException, ScriptException, URISyntaxException {
        String base = System.getProperty("rvn.config", null);
        ////System.out.println(System.getProperties().entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(" ")));
        if (base == null || base.trim().length() == 0) {
            base = Globals.userHome + File.separatorChar + ".m2";
            log.info("system property ${rvn.config} not set defaulting to {}", base);
        } else {
            log.info("system property ${rvn.config} set {}", base);
        }
        String name = base + File.separatorChar + ".rvn.json";

        globalConfigPath = Paths.get(name).toAbsolutePath();

        Globals.configs.add(Paths.get(name));

        Globals.configs.forEach(path -> {
            if (path.toFile().isDirectory()) {
                Globals.configFileNames.forEach(config -> {
                    try {
                        this.loadConfiguration(path.resolve(config), null);
                    } catch (Exception ex) {
                        LoggerFactory.getLogger(ConfigFactory.class).error(null, ex);
                    }
                });
            } else {
                try {
                    this.loadConfiguration(path, null);
                } catch (Exception ex) {
                    LoggerFactory.getLogger(ConfigFactory.class).error(null, ex);
                }
            }
        });

        // the default global config is the one at ~/.m2/.rvn.json - capture it
        // explicitly rather than Globals.config, which is displaced by every
        // subsequently loaded config
        defaultConfig = loadedConfigs.getOrDefault(Paths.get(name).toAbsolutePath(), Globals.config);
        // the global maven settings.xml mirrors act like "* -> *" redirects
        SettingsMirrors.ingest(Paths.get(base, "settings.xml"));
        return Globals.config;
    }

    public void addDefaultLocation() {

        if (Globals.locations.isEmpty()) {
            Globals.locations.add(Paths.get(".").toAbsolutePath().normalize().toString());
        }
    }

    public void reloadConfiguration(Path child) {
        this.loadConfiguration(child);
    }

    private Path loadConfiguration(Path configPath, NVV nvv) throws IOException, ScriptException, URISyntaxException {

        Globals.configs.add(configPath.toAbsolutePath());
        if (!configPath.startsWith("jar:") && !Files.exists(configPath)) {
            log.info(ANSI_WHITE + "{}" + ANSI_RESET + " doesn't exist, creating it", configPath);
            this.createConfiguration(configPath);
        } else {
            log.debug("{} exists", configPath);
        }
        pathWatcher.watch(configPath.toAbsolutePath().getParent());
        log.debug("loading configuration " + ANSI_WHITE + "{}" + ANSI_RESET, configPath);
        Reader scriptReader = openConfigReader(configPath);
        JsonReader reader = Json.createReader(scriptReader);
        JsonObject jsonObject = reader.readObject();
        rawConfigs.put(configPath.toAbsolutePath(), jsonObject);
        javax.script.Bindings result = (Bindings) new JsonObjectBindings(jsonObject);

        if (nvv != null) {
            result.put("projectCoordinates", nvv);
        }
        Config newConfig = buildConfiguration(configPath, result);
        loadedConfigs.put(configPath.toAbsolutePath(), newConfig);

        if (nvv == null) {
            if (oldConfigFormat.get()) {
                log.warn("{} uses the old config format - remove the \"config = { }\" wrapper", ANSI_WHITE + configPath + ANSI_RESET);
            }
            if (Globals.config == null) {
                // the first non-project config loaded is the global config -
                // later ones (e.g. a scanned directory's .rvn.json) must not
                // clobber it or the :: default build commands are lost
                Globals.config = newConfig;
                log.info("global configuration " + ANSI_WHITE + "{}" + ANSI_RESET, configPath);
            } else {
                log.debug("non-project configuration {}", configPath);
            }
        } else {
            if (oldConfigFormat.get()) {
                log.warn("project configuration {} {} - uses the old config format, remove the \"config = { }\" wrapper", ANSI_WHITE + configPath + ANSI_RESET, nvv);
            } else {
                log.info("project configuration " + ANSI_WHITE + "{}" + ANSI_RESET + " {}", configPath, nvv);
            }
            Globals.baseConfig.put(configPath, newConfig);

        }
        return configPath;
    }

    private static final Pattern OLD_CONFIG_FORMAT = Pattern.compile("^\\s*config\\b", Pattern.CASE_INSENSITIVE);

    /** set by openConfigReader when the config loaded on this thread used the old wrapper format */
    private final ThreadLocal<Boolean> oldConfigFormat = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /**
     * Resolve a config file path entry - "~" expands to the user home
     * directory, relative entries are resolved against the config file
     * directory and normalised to absolute.
     */
    private static Path resolveConfigPath(String s, Path base) {
        String expanded = s;
        if (expanded.equals("~") || expanded.startsWith("~/")) {
            expanded = System.getProperty("user.home") + expanded.substring(1);
        }
        Path p = Paths.get(expanded);
        if (!p.isAbsolute()) {
            p = base.resolve(p).normalize();
        }
        return p;
    }

    /**
     * Expand a "glob:" locations entry by walking the filesystem and
     * matching whole directory paths against the glob pattern. "~" expands
     * to the user home; a relative pattern is matched against paths
     * relative to the config file's directory, an absolute one against the
     * full path. The walk starts at the longest literal leading directory
     * of the pattern (the base directory for relative patterns).
     * Package private for testing.
     */
    List<String> expandGlobLocation(String glob, Path base) {
        String expanded = glob;
        if (expanded.equals("~") || expanded.startsWith("~/")) {
            expanded = System.getProperty("user.home") + expanded.substring(1);
        }
        Path patternPath = Paths.get(expanded);
        boolean absolute = patternPath.isAbsolute();
        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + expanded);
        Path walkRoot = absolute ? globWalkRoot(patternPath) : base;
        List<String> matches = new ArrayList<>();
        if (walkRoot == null) {
            log.warn("glob location has no literal directory prefix, not walking {}", expanded);
            return matches;
        }
        final Path root = walkRoot.toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            log.warn("glob location walk root is not a directory {}", root);
            return matches;
        }
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    Path candidate = absolute ? dir : root.relativize(dir);
                    if (matcher.matches(candidate)) {
                        matches.add(dir.toString());
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException x) {
            log.warn("glob location {} walk failed {}", expanded, x.getMessage());
        }
        if (matches.isEmpty()) {
            log.warn("glob location matched nothing {}", expanded);
        } else {
            log.debug("glob location {} matched {}", expanded, matches);
        }
        return matches;
    }

    /**
     * The longest literal (no glob characters) leading directory of a glob
     * pattern - the walk root. Returns null when even the first name
     * component is a glob, i.e. there is no safe walk root.
     */
    private static Path globWalkRoot(Path patternPath) {
        Path root = null;
        for (Path name : patternPath) {
            if (name.toString().matches(".*[*?\\[\\]{}].*")) {
                break;
            }
            root = root == null ? patternPath.getRoot().resolve(name.toString()) : root.resolve(name.toString());
        }
        return root;
    }

    /**
     * Open the config, sniffing the head with a Scanner for the legacy
     * "config = { }" wrapper - warn but carry on using the config.
     * Package private for testing.
     */
    Reader openConfigReader(Path configPath) throws IOException {
        BufferedReader reader = Files.newBufferedReader(configPath);
        reader.mark(64);
        Scanner scanner = new Scanner(reader);
        boolean oldFormat = scanner.hasNext() && OLD_CONFIG_FORMAT.matcher(scanner.next()).find();
        reader.reset();
        if (oldFormat) {
            // set (not just when true) so a strict config read after an old
            // format one on the same thread doesn't inherit the flag
            oldConfigFormat.set(true);
            skipToEquals(reader);
        } else {
            oldConfigFormat.set(false);
        }
        return reader;
    }

    /** consume the legacy "config =" assignment prefix */
    private static void skipToEquals(BufferedReader reader) throws IOException {
        int c;
        while ((c = reader.read()) != -1 && c != '=') {
            // skip
        }
    }

    /**
     * The nearest ancestor directory config of the given config file, falling
     * back to the global config (~/.m2/.rvn.json) as the root of the chain.
     */
    private Config parentConfigOf(Path configPath) {
        Path self = configPath.toAbsolutePath().normalize();
        for (Path dir = self.getParent(); dir != null; dir = dir.getParent()) {
            for (String name : Globals.configFileNames) {
                Config config = loadedConfigs.get(dir.resolve(name));
                if (config != null && !config.configPath.toAbsolutePath().normalize().equals(self)) {
                    return config;
                }
            }
        }
        Config global = Globals.config;
        if (global != null && global.configPath != null
                && !global.configPath.toAbsolutePath().normalize().equals(self)) {
            return global;
        }
        return null;
    }

    private Config buildConfiguration(Path configPath, Map result) {
        Optional<NVV> oNvv = Optional.ofNullable((NVV) result.get("projectCoordinates"));

        Config config = new Config(configPath);

        // inherit defaults from the nearest ancestor config - the file's own
        // keys override below
        Config parent = parentConfigOf(configPath);
        if (parent != null) {
            config.inheritFrom(parent);
        }

        //TODO merge
        if (oNvv.isPresent()) {
            config.mvnOptsMap.remove(oNvv.get());
            config.mvnArgsMap.remove(oNvv.get());
            config.timeoutMap.remove(oNvv.get());
            config.mvnCmdMap.remove(oNvv.get());
            config.mavenHomeMap.remove(oNvv.get());
            config.javaHomeMap.remove(oNvv.get());
            config.interruptMap.remove(oNvv.get());
            config.settingsMap.remove(oNvv.get());
            config.batchWaitMap.remove(oNvv.get());
            config.reuseOutputMap.remove(oNvv.get());
            config.commands.remove(oNvv.get().toString());
        }

        String key = null;
        if (result.containsKey(key = "mvnCmd")) {

            if (oNvv.isPresent()) {
                config.mvnCmdMap.put(oNvv.get(), (String) result.get(key));
            } else {
                config.mvnCmd = (String) result.get(key);
            }

        } else {
            if (!oNvv.isPresent()) {
                log.debug("{}", System.getProperty("os.name"));
                config.mvnCmd = System.getProperty("os.name").regionMatches(true, 0, "windows", 0, 7) ? "mvn.cmd" : "mvn";
            }
        }

        log.debug("{} {} because os.name={} override with mvnCmd: 'mvn' in config file", key, config.mvnCmd, System.getProperty("os.name"));

        if (result.containsKey(key = "mavenHome")) {
            // the maven home used for in-process (daemon) builds - classworlds
            // configuration is read from ${maven.home}/bin/m2.conf
            if (oNvv.isPresent()) {
                config.mavenHomeMap.put(oNvv.get(), (String) result.get(key));
            } else {
                config.mavenHome = (String) result.get(key);
            }
            log.info("mavenHome {}", config.mavenHome);
        }

        if (result.containsKey(key = "showOutput")) {
            config.showOutput = (Boolean) result.get(key);
            log.debug("{} {}", key, config.showOutput);
        }

        if (result.containsKey(key = "saveFails")) {
            config.saveFails = (Boolean) result.get(key);
            log.debug("{} {}", key, config.saveFails);
        }
        if (result.containsKey(key = "locations")) {
            if (!Globals.cliLocations.isEmpty() && configPath.toAbsolutePath().equals(globalConfigPath)) {
                // CLI directory args override the global config locations
                log.info("ignoring global config locations - overridden by command line args {}", Globals.cliLocations);
            } else {
                List<String> v = (List) result.get(key);
                Path base = configPath.toAbsolutePath().getParent();
                List<String> resolved = new ArrayList<>();
                for (String s : v) {
                    if (s.startsWith("!")) {
                        continue;
                    } else if (s.startsWith("glob:")) {
                        resolved.addAll(expandGlobLocation(s.substring("glob:".length()), base));
                    } else {
                        resolved.add(resolveConfigPath(s, base).toString());
                    }
                }
                // a config file sitting at the root of a registered location
                // overrides it - e.g. /media/work/.rvn.json replaces "/media/work/"
                if (!resolved.isEmpty()) {
                    locations.removeIf(l -> Paths.get(l).toAbsolutePath().normalize().equals(base));
                }
                resolved.forEach(locations::add);
                log.debug("{} {}", key, locations);
            }
        } else {
            // no locations in the config - default to the config file's own directory
            locations.add(configPath.toAbsolutePath().getParent().toString());
        }
        if (result.containsKey(key = "repositories")) {
            List<String> v = (List) result.get(key);
            repositories.addAll(v.stream().filter(s -> !s.startsWith("!"))
                    .collect(toList()));
            log.debug("{} {}", key, repositories);
        } else {
            repositories.add(Globals.userHome + File.separator + ".m2" + File.separator + "repository");
        }
        if (result.containsKey(key = "repositoryRedirects")) {
            List<String> v = (List) result.get(key);
            v.stream().filter(s -> !s.startsWith("!")).forEach(s -> {
                String[] parts = s.split("->");
                if (parts.length != 2) {
                    log.warn("invalid repositoryRedirects entry '{}' - expected 'remoteRoot -> localRoot'", s);
                    return;
                }
                String remote = parts[0].trim();
                if (remote.equals("*")) {
                    // wildcard: fall back to searching all configured repositories
                    Globals.repositoryWildcardFallback = true;
                    log.info("repository wildcard fallback enabled for {} repositories", repositories.size());
                } else {
                    Path local = resolveConfigPath(parts[1].trim(), configPath.toAbsolutePath().getParent());
                    repositoryRedirects.put(remote, local);
                    log.info("repository redirect {} -> {}", remote, local);
                }
            });
        }

        if (result.containsKey(key = "excludedLocations")) {
            List<String> v = (List) result.get(key);
            Path base = configPath.toAbsolutePath().getParent();
            v.stream().filter(s -> !s.startsWith("!")).forEach(s -> {
                if (s.startsWith("glob:")) {
                    String[] parts = s.substring("glob:".length()).split(Pattern.quote(File.separator));
                    Path pattern = Path.of(parts[0], Arrays.copyOfRange(parts, 1, parts.length));
                    config.excludedLocations.add(pattern);
                    log.debug("excluding location pattern " + ANSI_WHITE + "{}" + ANSI_RESET, pattern);
                } else {
                    Path p = resolveConfigPath(s, base);
                    config.excludedLocations.add(p);
                    log.debug("excluding location " + ANSI_WHITE + "{}" + ANSI_RESET, p);
                }
            });
        }

        if (result.containsKey(key = "watchDirectories")) {
            Map v = (Map) result.get(key);
            if (v.containsKey("includes")) {
                config.matchDirIncludes.addAll((List) v.get("includes"));
                log.debug("{} includes {}", key, config.matchDirIncludes);
            }
            if (v.containsKey("excludes")) {
                config.matchDirExcludes.addAll((List) v.get("excludes"));
                log.debug("{} excludes {}", key, config.matchDirExcludes);
            }
        }

        if (result.containsKey(key = "activeFiles")) {
            Map v = (Map) result.get(key);
            if (v.containsKey("includes")) {
                config.matchFileIncludes.addAll((List) v.get("includes"));
                log.debug("{} includes {}", key, config.matchFileIncludes);
            }
            if (v.containsKey("excludes")) {
                config.matchFileExcludes.addAll((List) v.get("excludes"));
                log.debug("{} excludes {}", key, config.matchFileExcludes);
            }

        }

        if (result.containsKey(key = "activeArtifacts")) {
            Map v = (Map) result.get(key);
            if (v.containsKey("includes")) {
                config.matchArtifactIncludes.addAll((List) v.get("includes"));
                log.debug("{} includes {}", key, config.matchArtifactIncludes);
            }
            if (v.containsKey("excludes")) {
                config.matchArtifactExcludes.addAll((List) v.get("excludes"));
                log.debug("{} excludes {}", key, config.matchArtifactExcludes);
            }

        }

        if (result.containsKey(key = "buildCommands") || result.containsKey(key = "commands")) {
            if (!result.containsKey("buildCommands")) {
                // "commands" is the shorthand alias for "buildCommands"
                key = "commands";
            }
            Object v = result.get(key);
            if (v instanceof List) {
                List<String> commands = ((List<String>) v).stream().map(e
                        -> e.toString()).collect(Collectors.toList());
                // a bare list with no projectCoordinates is the default for
                // every project covered by this config file - the file's own
                // command replaces the inherited one for the key
                String projectKey = oNvv.isPresent() ? oNvv.get().toString() : "::";
                config.commands.remove(projectKey);
                config.addCommand(projectKey, commands);
            } else if (v instanceof Map) {
                ((Map<String, Object>) v).entrySet().forEach(e -> {
                    // the file's own command list replaces the inherited one
                    // for its key - projects under this config use it instead
                    // of the global command
                    config.commands.remove(e.getKey());
                    config.addCommand(e.getKey(), optionalArray(e.getValue()));
                });
            }
            log.debug("{}", v);

            if (oNvv.isPresent()) {
                log.debug("commands {} {}", oNvv, config.commands.get(oNvv.get().toString()));
            }
        }

        if (result.containsKey(key = "env")) {
            Object v = result.get(key);
            if (v instanceof Map) {
                ((Map<String, Object>) v).entrySet().forEach(e
                        -> config.env.put(e.getKey(), e.getValue().toString()));

            }
            log.debug("{}", v);

            if (oNvv.isPresent()) {
                log.debug("commands {} {}", oNvv, config.commands.get(oNvv.get().toString()));
            }

        }

        if (result.containsKey(key = "timeout")) {
            Integer v = (Integer) result.get(key);

            if (oNvv.isPresent()) {
                config.timeoutMap.put(oNvv.get(), Duration.ofSeconds(v));
            } else {
                config.timeout = Duration.ofSeconds(v);
            }
            log.debug("{} {}", key, v);
        }

        if (result.containsKey(key = "mvnOpts")) {
            String v = (String) result.get(key);
            if (oNvv.isPresent()) {
                config.mvnOptsMap.compute(oNvv.get(), (k, o) -> join(o, v));
            } else {
                config.mvnOpts = v.toString();
            }
            log.debug("{} {}", key, v);
        }

        if (result.containsKey(key = "javaHome")) {
            String v = (String) result.get(key);
            if (oNvv.isPresent()) {
                config.javaHomeMap.put(oNvv.get(), v.toString());
            } else {
                config.javaHome = v.toString();
            }
            log.debug("{} {}", key, v);
        }

        if (result.containsKey(key = "mvnArgs")) {
            Object v = (Object) result.get(key);
            String v2 = "";

            if (v instanceof String) {
                v2 = (String) v;
            } else if (v instanceof List) {
                v2 = ((List<String>) v).stream().map(s -> s.toString()).filter(s -> !s.startsWith("!")).collect(Collectors.joining(" "));
            }

            String v3 = v2;
            if (oNvv.isPresent()) {
                config.mvnArgsMap.compute(oNvv.get(), (k, o) -> join(" ", o == null ? "" : o, v3));
            } else {
                config.mvnArgs = v2.toString();
            }
            log.debug("{} {}", key, v);
        }

        if (result.containsKey(key = "plugins")) {
            Boolean v = (Boolean) result.get(key);
            if (oNvv.isPresent()) {
                config.processPluginMap.put(oNvv.get(), v);
            } else {
                config.processPlugin = v;
            }
            log.debug("{} {}", key, v);
        }

        if (result.containsKey(key = "followLinks")) {
            Boolean v = (Boolean) result.get(key);
            config.followLinks = v;
            log.debug("{} {}", key, v);
        }

        if (result.containsKey(key = "proxy")) {
            Boolean v = (Boolean) result.get(key);
            config.proxy = v;
            log.info("repository http proxy {}", v ? "enabled" : "disabled");
        }

        if (result.containsKey(key = "proxyPort")) {
            Integer v = (Integer) result.get(key);
            config.proxyPort = v;
            log.info("repository http proxy port {}", v);
        }

        if (result.containsKey(key = "commandPort")) {
            Integer v = (Integer) result.get(key);
            config.commandPort = v;
            log.info("http command listener port {}", v);
        }

        if (result.containsKey(key = "color")) {
            Boolean v = (Boolean) result.get(key);
            config.color = v;
            if (v) {
                Ansi.forceColor(true);
            }
            log.debug("{} {}", key, v);
        }

        if (result.containsKey(key = "daemon")) {
            Boolean v = (Boolean) result.get(key);
            if (oNvv.isPresent()) {
                config.daemonMap.put(oNvv.get(), v);
            } else {
                config.daemon = v;
            }
            log.debug("{} {}", key, v);
        }

        if (result.containsKey(key = "showOutput")) {
            Boolean v = (Boolean) result.get(key);
            if (oNvv.isPresent()) {
                config.showOutputMap.put(oNvv.get(), v);
            } else {
                config.showOutput = v;
            }
            log.debug("{} {}", key, v);
        }

        if (result.containsKey(key = "saveFails")) {
            config.saveFails = (Boolean) result.get(key);
            log.debug("{} {}", key, config.saveFails);
        }

        if (result.containsKey(key = "ignore")) {
            Boolean v = (Boolean) result.get(key);
            if (oNvv.isPresent()) {
            } else {
                config.showOutput = v;
            }
            log.debug("{} {}", key, v);
        }

        if (result.containsKey(key = "reuseOutput")) {
            Boolean v = (Boolean) result.get(key);
            if (oNvv.isPresent()) {
                config.reuseOutputMap.put(oNvv.get(), v);
            } else {
                config.reuseOutput = v;
            }
            log.debug("{} {}", key, v);
        }

        if (result.containsKey(key = "batchWait")) {
            Integer v = (Integer) result.get(key);
            if (oNvv.isPresent()) {
                config.batchWaitMap.put(oNvv.get(), Duration.ofSeconds(v));
            } else {
                config.batchWait = Duration.ofSeconds(v);
            }
            log.debug("{} {}", key, v);
        }

        if (result.containsKey(key = "interrupt")) {
            Boolean v = (Boolean) result.get(key);

            if (oNvv.isPresent()) {
                config.interruptMap.put(oNvv.get(), v);
            } else {
                config.interrupt = v;
            }
            log.debug("{} {}", key, v);
        }

        if (result.containsKey(key = "settings")) {
            String v = (String) result.get(key);

            if (oNvv.isPresent()) {
                config.settingsMap.put(oNvv.get(), v);
            } else {
                config.settings = v;
            }
            log.debug("{} {}", key, v);
            // mirrors in a project settings.xml feed the proxy redirect state
            SettingsMirrors.ingest(resolveConfigPath(v, configPath.toAbsolutePath().getParent()));
        }

        if (oNvv != null) {
            log.debug("add project specific settings");

        }
        return config;
    }

    public void findConfiguration(String uri) {
        Path dir = Paths.get(uri);
        log.debug(ANSI_WHITE + "searching {} for config" + ANSI_RESET, dir);
        findConfiguration(dir);
    }

    public void findConfiguration(Path path) {
        log.trace("{}", path);
        if (Config.isExcludedLocation(path)) {
            log.debug("excluded location {}", path);
            return;
        }
        try {
            if (Files.isDirectory(path)) {
                try (final Stream<Path> stream = Files.list(path)) {
                    stream.filter((child) -> pathWatcher.matchSafe(child))
                            .filter(child -> !Config.isExcludedLocation(child))
                            .filter(s2 -> !s2.toString().contains("repository"))
                            .forEach(this::findConfiguration);
                }
            } else if (path.getFileName() != null && configFileNames.contains(path.getFileName().toString())) {
                this.loadConfiguration(path);
            }
        } catch (RuntimeException ex) {
            Rvn.exit(1);
        } catch (IOException ex) {
            log.info("register failed1 {} {} {}", path, ex.getClass().getName(), ex.getMessage());
        }
    }

    public boolean isConfigFileSafe(Path path) {
        try {
            return isConfigFile(path);
        } catch (Exception x) {
            return false;
        }
    }

    public static boolean isConfigFile(Path path) {
        // .lock.rvn build lock files are not configs - they merely end with .rvn
        if (path.getFileName() != null && path.getFileName().toString().endsWith(Globals.lockFileName)) {
            return false;
        }
        Config config = Config.getConfig(path); //FIXME should return global config?
        try {
            return (Files.exists(path) && config != null && Files.isSameFile(path, config.configPath))
                    || configFileNames.stream().filter(s -> path.toAbsolutePath().toString().endsWith(s)).findFirst().isPresent();
        } catch (IOException ex) {
        }
        return false;
    }

    private void createConfiguration(Path config) throws IOException {
        URL configURL = Thread.currentThread().getContextClassLoader().getResource("rvn.json");
        try (Reader reader = new InputStreamReader(configURL.openStream()); Writer writer = new FileWriter(config.toFile());) {
            while (reader.ready()) {
                writer.write(reader.read());
            }
            writer.flush();
        }
        log.info("written new configuration to " + ANSI_WHITE + "{}" + ANSI_RESET, config);
    }

    public static Config getGlobalConfig() {
        return Globals.config;
    }

    /** the default global config (e.g. ~/.m2/.rvn.json) - never displaced by discovered configs */
    private static Config defaultConfig;
    /** absolute path of the global config file - its locations are overridden by CLI directory args */
    private static Path globalConfigPath;

    public static Config getDefaultConfig() {
        return defaultConfig;
    }

    /** every loaded config, keyed by absolute config file path */
    private static final Map<Path, Config> loadedConfigs = new LinkedHashMap<>();

    /** raw parsed JSON of every loaded config file, keyed by absolute config file path */
    private static final Map<Path, JsonObject> rawConfigs = new java.util.concurrent.ConcurrentHashMap<>();

    public static Config loadedConfigAt(Path configFile) {
        return configFile == null ? null : loadedConfigs.get(configFile.toAbsolutePath());
    }

    /** the raw parsed JSON of a loaded config file, or null */
    public static JsonObject rawConfigAt(Path configFile) {
        return configFile == null ? null : rawConfigs.get(configFile.toAbsolutePath());
    }

    /**
     * Remove a deleted config file from the loaded configs. Unlike a modify
     * (which recreates a missing file), a delete must not resurrect it.
     */
    public void removeConfiguration(Path configPath) {
        Path abs = configPath.toAbsolutePath().normalize();
        Config removed = loadedConfigs.remove(abs);
        rawConfigs.remove(abs);
        Globals.configs.remove(abs);
        Globals.baseConfig.remove(abs);
        if (removed != null) {
            log.info("removed configuration " + ANSI_WHITE + "{}" + ANSI_RESET, configPath);
        } else {
            log.debug("no loaded config for {}", configPath);
        }
    }

    public void reloadConfiguration() throws Exception {
        keys.forEach(k -> k.cancel());
        this.init();
        this.loadDefaultConfiguration();
        this.scan();
    }

    private void init() {
        thenStarted = Instant.now();
        thenFinished = Instant.now();
    }

    public void toggleCommand(NVV nvv, String cmd) {
        Config config = Config.of(nvv);

        config.commands.entrySet().stream().filter(e -> Rvn.getProject().matchNVV(nvv, e.getKey())).map(e -> e.getValue()).forEach(list
                -> {
            int i = list.indexOf(cmd);
            if (i >= 0) {
                list.set(i, this.toggleCommand(cmd));
            }
        });
    }

    public String toggleCommand(String cmd) {
        if (cmd.startsWith("!")) {
            log.info("toggle command " + ANSI_BOLD + ANSI_WHITE + "{} " + ANSI_RED + " on" + ANSI_RESET, cmd);
            return cmd.substring(1);
        } else {
            log.info("toggle command " + ANSI_BOLD + ANSI_WHITE + "{} " + ANSI_RED + " off" + ANSI_RESET, cmd);
            return "!" + cmd;
        }
    }

    public void writeHistory() {

    }

    public void readHistory() {

    }

    public void scanForConfigs(Path d) {
        log.info("scanning path : {}", d);
        if (d == null || d.toFile() == null || !d.toFile().isDirectory()) {
            log.info("no path, use `realpath .`");

            if (!d.toFile().isDirectory() || d.toFile().isFile()) {
                d = d.getParent();
            } else
            try {
                d = Path.of(".").toRealPath();
            } catch (IOException ex) {
                throw new RuntimeException(new FileNotFoundException("no path"));
            }
        }

        Arrays.stream(d.toFile().listFiles())
                .map(File::getAbsoluteFile)
                .map(File::toPath)
                .filter(this::isConfigFileSafe)
                .forEach(Globals.configs::add);
    }

    public void scan() {
        log.info("scanning for projects");
        List<Path> roots = locations.stream().map(Path::of).collect(toList());
        // one thread per location - each tree walk is independent
        try (ExecutorService executor = Executors.newFixedThreadPool(Math.max(1, roots.size()))) {
            List<Future<?>> futures = new ArrayList<>();
            roots.forEach(p -> futures.add(executor.submit(() -> scan(p))));
            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (ExecutionException ex) {
                    log.warn("scan failed {}", ex.getMessage());
                }
            }
        }
        if (!log.isDebugEnabled()) {
            log.info("adding projects");
        }
    }

    private void scan(Path p) {
        File[] files = p.toFile().listFiles();
        if (files == null) {
            return;
        }
        // load any config file sitting directly under this directory first so
        // its locations/excludedLocations are in effect for this traversal -
        // otherwise the deferred watcher load races the walk
        Arrays.stream(files)
                .filter(f -> f.isFile() && configFileNames.contains(f.getName()))
                .forEach(f -> {
                    try {
                        this.loadConfiguration(f.toPath());
                    } catch (Exception ex) {
                        log.warn("loading {} {}", f, ex.getMessage());
                    }
                });
        for (File file : files) {
            Path path = file.toPath();
            if (Config.isExcludedLocation(path)) {
                log.trace("excluded location {}", path);
                continue;
            }
            if (file.isDirectory() && pathWatcher.matchDirectories(path)) {
                scan(path);
            } else if (file.getName().equals(Globals.lockFileName)) {
                removeStaleLock(path);
            } else if (pathWatcher.matchFiles(path)) {
                if (Rvn.getConfigFactory().isConfigFile(file.toPath())) {
                    Globals.configs.add(path);
                } else if (Project.isPom(file.toPath())) {
                    Globals.locations.add(file.getParentFile().getAbsolutePath());
                    log.trace("adding project {}", file.getParent());
                }
            }
        }
    }

    /**
     * Remove a .lock.rvn left behind by a killed or crashed build - any lock
     * older than this Rvn run's start time cannot belong to a build started
     * by this process, so it is stale.
     */
    private void removeStaleLock(Path lockFile) {
        try {
            FileTime modified = Files.getLastModifiedTime(lockFile);
            if (modified.toInstant().isBefore(Globals.startTime)) {
                if (Files.deleteIfExists(lockFile)) {
                    log.info("removed stale lock {}", ANSI_WHITE + lockFile + ANSI_RESET);
                }
            } else {
                log.trace("lock {} created by this run", lockFile);
            }
        } catch (IOException ex) {
            log.debug("removing stale lock {} - {}", lockFile, ex.getMessage());
        }
    }

}
