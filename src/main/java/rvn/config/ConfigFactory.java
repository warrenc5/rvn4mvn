package rvn.config;
import rvn.project.Project;
import rvn.project.NVV;
import rvn.watcher.PathWatcher;
import rvn.Rvn;
import rvn.Globals;
import rvn.util.Ansi;

import au.com.devnull.graalson.JsonObjectBindings;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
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
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
        String name = base + File.separatorChar + ".rvn.json";
        ////System.out.println(System.getProperties().entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining("\n")));
        if (base == null || base.trim().length() == 0) {
            base = System.getProperty("rvn.config", Globals.userHome + File.separatorChar + ".m2");
            name = base + File.separatorChar + ".rvn.json";
            log.info("system property ${rvn.config} not set defaulting to {}", name);
        } else {
            log.info("system property ${rvn.config} set {}, resolving {}", base, name);
        }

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
            log.info("{} exists", configPath);
        }
        pathWatcher.watch(configPath.toAbsolutePath().getParent());
        log.info("loading configuration " + ANSI_WHITE + "{}" + ANSI_RESET, configPath);

        Reader scriptReader = Files.newBufferedReader(configPath);
        JsonReader reader = Json.createReader(scriptReader);
        JsonObject jsonObject = reader.readObject();
        javax.script.Bindings result = (Bindings) new JsonObjectBindings(jsonObject);

        if (nvv != null) {
            result.put("projectCoordinates", nvv);
        }
        Config newConfig = buildConfiguration(configPath, result);

        if (nvv == null) {
            Globals.config = newConfig;
            log.info("global configuration " + ANSI_WHITE + "{}" + ANSI_RESET, configPath);
        } else {
            log.info("project configuration " + ANSI_WHITE + "{} {}" + ANSI_RESET, configPath, nvv);
            Globals.baseConfig.put(configPath, newConfig);

        }
        return configPath;
    }

    private Config buildConfiguration(Path configPath, Map result) {
        Optional<NVV> oNvv = Optional.ofNullable((NVV) result.get("projectCoordinates"));

        Config config = new Config(configPath);

        //TODO merge
        if (oNvv.isPresent()) {
            config.mvnOptsMap.remove(oNvv.get());
            config.mvnArgsMap.remove(oNvv.get());
            config.timeoutMap.remove(oNvv.get());
            config.mvnCmdMap.remove(oNvv.get());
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

        if (result.containsKey(key = "showOutput")) {
            config.showOutput = (Boolean) result.get(key);
            log.debug("{} {}", key, config.showOutput);
        }
        if (result.containsKey(key = "locations")) {
            List<String> v = (List) result.get(key);
            locations.addAll(v.stream().filter(s -> !s.startsWith("!"))
                    .collect(toList()));
            log.debug("{} {}", key, locations);
        } else {
            locations.add(System.getProperty("user.dir"));
        }
        if (result.containsKey(key = "repositories")) {
            List<String> v = (List) result.get(key);
            repositories.addAll(v.stream().filter(s -> !s.startsWith("!"))
                    .collect(toList()));
            log.debug("{} {}", key, repositories);
        } else {
            repositories.add(System.getProperty("user.home.dir")+"/.m2/repository");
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

        if (result.containsKey(key = "buildCommands")) {
            Object v = result.get(key);
            if (v instanceof List) {
                List<String> commands = ((List<String>) v).stream().map(e
                        -> e.toString()).collect(Collectors.toList());
                if (oNvv.isPresent()) {
                    config.addCommand(oNvv.get().toString(),
                            commands);
                }
            } else if (v instanceof Map) {
                ((Map<String, Object>) v).entrySet().forEach(e
                        -> config.addCommand(e.getKey(), optionalArray(e.getValue())));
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
        try {
            if (Files.isDirectory(path)) {
                try (final Stream<Path> stream = Files.list(path)) {
                    stream.filter((child) -> pathWatcher.matchSafe(child))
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
        Config config = getConfig(path); //FIXME should return global config?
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

    public Config getGlobalConfig() {
        return Globals.config;
    }

    public Config getConfig(String nvvMatch) {
        var nvv = Globals.buildIndex.stream()
                .filter(i -> project.matchNVV(i, nvvMatch)).findAny();

        if (nvv.isPresent()) {
            return this.getConfig(nvv.get());
        } else {
            log.warn("no config found for {}", nvvMatch);
            return Globals.config;
        }
    }

    public Config getConfig(NVV nvv) {
        Path path = buildArtifact.get(nvv);
        if (path == null) {
            return Globals.config;
        }
        return getConfig(path);
    }

    public static Config getConfig(Path path) {
        Path configPath = findMaximumPathMatch(path);
        Config config = baseConfig.get(configPath);
        if (config == null) {
            return Globals.config;
        } else {
            //log.info("using config " + configPath.toString());
            return config;
        }
    }

    private static Path findMaximumPathMatch(Path path) {
        int max = 0;
        Path result = null;
        for (Path key : baseConfig.keySet()) {
            if (path.startsWith(key.getParent()) && key.getParent().toString().length() > max) {
                result = key;
                max = key.getParent().toString().length();
            }
        };
        return result;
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
        locations.stream().map(Path::of)
                .forEach(this::scan);
        if (!log.isDebugEnabled()) {
            log.info("adding projects");
        }
    }

    private void scan(Path p) {
        File[] files = p.toFile().listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            Path path = file.toPath();
            if (file.isDirectory() && pathWatcher.matchDirectories(path)) {
                scan(file.toPath());
            } else if (pathWatcher.matchFiles(path)) {
                if (Rvn.getConfigFactory().isConfigFile(file.toPath())) {
                    Globals.configs.add(p);
                } else if (Project.isPom(file.toPath())) {
                    Globals.locations.add(file.getParentFile().getAbsolutePath());
                    log.debug("adding project{}", file.getParent());
                }
            }
        }
    }

}
