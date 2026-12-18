/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package rvn.config;
import rvn.project.Project;
import rvn.project.NVV;
import rvn.Rvn;
import rvn.Globals;

import static java.lang.Boolean.FALSE;
import java.io.File;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.stream.Collectors;

/**
 *
 * @author wozza
 */
public class Config {

    private Logger log = LoggerFactory.getLogger(this.getClass());
    private static final Logger slog = LoggerFactory.getLogger(Config.class);

    public static Config of(NVV nvv) {
        return getConfig(nvv);
    }

    public static Config getConfig(String nvvMatch) {
        var nvv = Globals.buildIndex.stream()
                .filter(i -> Rvn.getProject().matchNVV(i, nvvMatch)).findAny();

        if (nvv.isPresent()) {
            return getConfig(nvv.get());
        } else {
            slog.warn("no config found for {}", nvvMatch);
            return Globals.config;
        }
    }

    public static Config getConfig(NVV nvv) {
        Path path = Globals.buildArtifact.get(nvv);
        if (path == null) {
            return Globals.config;
        }
        return getConfig(path);
    }

    public static Config getConfig(Path path) {
        Path configPath = findMaximumPathMatch(path);
        Config config = configPath == null ? null : Globals.baseConfig.get(configPath);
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
        for (Path key : Globals.baseConfig.keySet()) {
            if (path.startsWith(key.getParent()) && key.getParent().toString().length() > max) {
                result = key;
                max = key.getParent().toString().length();
            }
        };
        return result;
    }

    public String mvnCmd;
    public String mavenHome;
    public Boolean showOutput = true;
    /** when false, fail map entries for projects under this config are not persisted to disk */
    public Boolean saveFails = true;
    public Boolean interrupt;
    public String settings;
    public Boolean reuseOutput = true;
    public Boolean daemon = false;
    public Boolean processPlugin = false;
    public String mvnOpts;
    public String javaHome;
    public String mvnArgs;
    public Duration batchWait;
    public Duration timeout;
    public Boolean ignore = false;

    public Map<String, String> env;
    public Map<String, List<String>> commands;
    public Map<NVV, String> lastCommand;

    public Map<NVV, String> mvnCmdMap;
    public Map<NVV, String> mavenHomeMap;
    public Map<NVV, Duration> batchWaitMap;
    public Map<NVV, Duration> timeoutMap;
    public Map<NVV, Boolean> interruptMap;
    public Map<NVV, String> settingsMap;
    public Map<NVV, String> mvnOptsMap;
    public Map<NVV, String> javaHomeMap;
    public Map<NVV, String> mvnArgsMap;
    public Map<NVV, Boolean> reuseOutputMap;
    public Map<NVV, Boolean> showOutputMap;
    public Map<NVV, Boolean> daemonMap;
    public Map<NVV, Boolean> processPluginMap;

    public List<String> matchFileIncludes;
    public List<String> matchFileExcludes;
    public List<String> matchDirIncludes;
    public List<String> matchDirExcludes;
    public List<String> matchArtifactIncludes;
    public List<String> matchArtifactExcludes;
    public Path configPath;
    /** the ancestor config this one inherits defaults from - null for the root */
    public Config parent;
    public boolean followLinks;
    /** serve the repository http proxy on its port - set "proxy": false to disable */
    public boolean proxy = true;
    /** the port the repository http proxy binds - 0 lets the OS pick an ephemeral port */
    public int proxyPort = 8443;
    /** the port the http command listener binds - 0 (default) picks an ephemeral port */
    public int commandPort = 0;
    /** force ansi escape codes on even when stdout is piped - true by default */
    public boolean color = true;
    public List<Path> excludedLocations = new ArrayList<>();

    /** compiled ant patterns for excludedLocations entries containing glob characters */
    private static final Map<Path, Pattern> excludedPatternCache = new java.util.concurrent.ConcurrentHashMap<>();
    /** the file separator character escaped for use in a regex character class */
    private static final String FS_CLASS = File.separatorChar == '\\' ? "\\\\" : String.valueOf(File.separatorChar);

    public Config(Path configPath) {
        this.configPath = configPath;
        init();
    }

    public void init() {
        reuseOutput = FALSE;
        mvnOpts = "";
        javaHome = "";
        mvnArgs = "";

        batchWait = Duration.ofSeconds(0);
        interrupt = Boolean.FALSE;
        env = new HashMap<>();
        lastCommand = new HashMap<>();
        mvnCmdMap = new HashMap<>();
        mavenHomeMap = new HashMap<>();
        batchWaitMap = new HashMap<>();
        timeout = Duration.ofMinutes(2);
        timeoutMap = new HashMap<>();
        interruptMap = new HashMap<>();
        settingsMap = new HashMap<>();
        mvnOptsMap = new HashMap<>();
        javaHomeMap = new HashMap<>();
        mvnArgsMap = new HashMap<>();
        reuseOutputMap = new HashMap<>();
        showOutputMap = new HashMap<>();
        daemonMap = new HashMap<>();
        processPluginMap = new HashMap<>();

        matchFileIncludes = new ArrayList<>();
        matchFileExcludes = new ArrayList<>();
        matchDirIncludes = new ArrayList<>();
        matchDirExcludes = new ArrayList<>();
        matchArtifactIncludes = new ArrayList<>();
        matchArtifactExcludes = new ArrayList<>();
        excludedLocations = new ArrayList<>();

        commands = new LinkedHashMap<>();
    }

    /**
     * Seed this config's defaults from an ancestor config - values explicitly
     * set in this config's file override during buildConfiguration. Maps and
     * pattern lists are merged additively.
     */
    public void inheritFrom(Config parent) {
        this.parent = parent;
        this.mvnCmd = parent.mvnCmd;
        this.mavenHome = parent.mavenHome;
        this.showOutput = parent.showOutput;
        this.saveFails = parent.saveFails;
        this.interrupt = parent.interrupt;
        this.settings = parent.settings;
        this.reuseOutput = parent.reuseOutput;
        this.daemon = parent.daemon;
        this.processPlugin = parent.processPlugin;
        this.mvnOpts = parent.mvnOpts;
        this.javaHome = parent.javaHome;
        this.mvnArgs = parent.mvnArgs;
        this.batchWait = parent.batchWait;
        this.timeout = parent.timeout;
        this.ignore = parent.ignore;
        this.followLinks = parent.followLinks;
        this.proxy = parent.proxy;
        this.proxyPort = parent.proxyPort;
        this.commandPort = parent.commandPort;
        this.color = parent.color;

        this.env.putAll(parent.env);
        parent.commands.forEach(this::addCommand);
        parent.mvnCmdMap.forEach(this.mvnCmdMap::put);
        parent.mavenHomeMap.forEach(this.mavenHomeMap::put);
        parent.batchWaitMap.forEach(this.batchWaitMap::put);
        parent.timeoutMap.forEach(this.timeoutMap::put);
        parent.interruptMap.forEach(this.interruptMap::put);
        parent.settingsMap.forEach(this.settingsMap::put);
        parent.mvnOptsMap.forEach(this.mvnOptsMap::put);
        parent.javaHomeMap.forEach(this.javaHomeMap::put);
        parent.mvnArgsMap.forEach(this.mvnArgsMap::put);
        parent.reuseOutputMap.forEach(this.reuseOutputMap::put);
        parent.showOutputMap.forEach(this.showOutputMap::put);
        parent.daemonMap.forEach(this.daemonMap::put);
        parent.processPluginMap.forEach(this.processPluginMap::put);

        this.matchFileIncludes.addAll(parent.matchFileIncludes);
        this.matchFileExcludes.addAll(parent.matchFileExcludes);
        this.matchDirIncludes.addAll(parent.matchDirIncludes);
        this.matchDirExcludes.addAll(parent.matchDirExcludes);
        this.matchArtifactIncludes.addAll(parent.matchArtifactIncludes);
        this.matchArtifactExcludes.addAll(parent.matchArtifactExcludes);
        this.excludedLocations.addAll(parent.excludedLocations);

        log.debug("inheriting from {} {}", parent.configPath, parent);
    }

    /**
     * True when the path is (or is under) an excluded location of any config
     * governing its hierarchy - excluded locations are resolved absolute at
     * load time, relative entries being resolved against the config file
     * directory.
     */
    /**
     * Compile an ant style glob to an anchored regex - "*" and "?" match
     * within a name segment, "**" crosses directory boundaries and
     * "{a,b}" is alternation.
     */
    public static Pattern antToPattern(String ant) {
        StringBuilder sb = new StringBuilder("^");
        for (int i = 0; i < ant.length(); i++) {
            char c = ant.charAt(i);
            if (c == '*') {
                if (i + 1 < ant.length() && ant.charAt(i + 1) == '*') {
                    sb.append(".*");
                    i++;
                } else {
                    sb.append("[^" + FS_CLASS + "]*");
                }
            } else if (c == '?') {
                sb.append("[^" + FS_CLASS + "]");
            } else if (c == '{') {
                int end = ant.indexOf('}', i);
                if (end < 0) {
                    sb.append("\\{");
                } else {
                    sb.append("(?:");
                    String[] alts = ant.substring(i + 1, end).split(",", -1);
                    for (int j = 0; j < alts.length; j++) {
                        sb.append(j > 0 ? "|" : "").append(Pattern.quote(alts[j]));
                    }
                    sb.append(')');
                    i = end;
                }
            } else if (".^$|[]()+\\".indexOf(c) >= 0) {
                sb.append('\\').append(c);
            } else {
                sb.append(c);
            }
        }
        return Pattern.compile(sb.append('$').toString());
    }

    public static boolean isExcludedLocation(Path path) {
        if (path == null) {
            return false;
        }
        Path abs = path.toAbsolutePath().normalize();
        List<Config> configs = configsFor(abs);
        for (Path p = abs; p != null; p = p.getParent()) {
            String s = p.toString();
            for (Config config : configs) {
                for (Path excluded : config.excludedLocations) {
                    if (isGlob(excluded)) {
                        Pattern pattern = excludedPatternCache.computeIfAbsent(excluded, e -> antToPattern(e.toString()));
                        if (pattern.matcher(s).matches()) {
                            return true;
                        }
                    } else if (p.startsWith(excluded)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** true when the excluded location is a glob pattern e.g. &#42;&#42;/repository/&#42;&#42; */
    private static boolean isGlob(Path excluded) {
        String s = excluded.toString();
        return s.contains("*") || s.contains("?") || s.contains("{");
    }

    /**
     * Additive configs for a path - the default global config plus the config
     * file in each directory walking up the path hierarchy, nearest-first.
     */
    public static List<Config> configsFor(Path path) {
        List<Config> configs = new ArrayList<>();
        Set<Config> seen = new HashSet<>();
        Config def = ConfigFactory.getDefaultConfig();
        if (def != null && seen.add(def)) {
            configs.add(def);
        }
        for (Path dir = path.toAbsolutePath().getParent(); dir != null; dir = dir.getParent()) {
            for (String name : Globals.configFileNames) {
                Config config = configAt(dir.resolve(name));
                if (config != null && seen.add(config)) {
                    configs.add(config);
                }
            }
        }
        return configs;
    }

    /** the loaded config for a config file path, or null */
    private static Config configAt(Path configFile) {
        Config config = ConfigFactory.loadedConfigAt(configFile);
        if (config == null && Globals.config != null && Globals.config.configPath != null
                && Globals.config.configPath.toAbsolutePath().equals(configFile.toAbsolutePath())) {
            config = Globals.config;
        }
        return config;
    }

    public void addCommand(String projectKey, List<String> newCommandList) {
        if (log.isTraceEnabled()) {
            log.trace("== {} {} {}", projectKey, newCommandList, newCommandList);
        }

        commands.compute(projectKey, (key, oldValue) -> {

            List<String> newList = new ArrayList<>();
            if (oldValue != null) {
                newList.addAll(
                        oldValue.stream()
                                .filter(v -> oldValue.contains(v))
                                .collect(Collectors.toList()));

                List<String> newCommands = newCommandList.stream().filter(v -> !oldValue.contains(v))
                        .collect(Collectors.toList());
                newList.addAll(newCommands);
            } else {
                newList.addAll(newCommandList);
            }
            return newList;
        });

        log.debug("{}  {}", projectKey, commands.get(projectKey));
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("Config{mvnCmd=").append(mvnCmd);
        sb.append(", showOutput=").append(showOutput);
        sb.append(", saveFails=").append(saveFails);
        sb.append(", interrupt=").append(interrupt);
        sb.append(", settings=").append(settings);
        sb.append(", reuseOutput=").append(reuseOutput);
        sb.append(", daemon=").append(daemon);
        sb.append(", processPlugin=").append(processPlugin);
        sb.append(", mvnOpts=").append(mvnOpts);
        sb.append(", javaHome=").append(javaHome);
        sb.append(", mvnArgs=").append(mvnArgs);
        sb.append(", batchWait=").append(batchWait);
        sb.append(", timeout=").append(timeout);
        sb.append(", commands=").append(commands);
        sb.append(", lastCommand=").append(lastCommand);
        sb.append(", mvnCmdMap=").append(mvnCmdMap);
        sb.append(", batchWaitMap=").append(batchWaitMap);
        sb.append(", timeoutMap=").append(timeoutMap);
        sb.append(", interruptMap=").append(interruptMap);
        sb.append(", settingsMap=").append(settingsMap);
        sb.append(", mvnOptsMap=").append(mvnOptsMap);
        sb.append(", proxy=").append(proxy);
        sb.append(", proxyPort=").append(proxyPort);
        sb.append(", commandPort=").append(commandPort);
        sb.append(", javaHomeMap=").append(javaHomeMap);
        sb.append(", mvnArgsMap=").append(mvnArgsMap);
        sb.append(", reuseOutputMap=").append(reuseOutputMap);
        sb.append(", showOutputMap=").append(showOutputMap);
        sb.append(", daemonMap=").append(daemonMap);
        sb.append(", processPluginMap=").append(processPluginMap);
        sb.append(", matchFileIncludes=").append(matchFileIncludes);
        sb.append(", matchFileExcludes=").append(matchFileExcludes);
        sb.append(", matchDirIncludes=").append(matchDirIncludes);
        sb.append(", matchDirExcludes=").append(matchDirExcludes);
        sb.append(", matchArtifactIncludes=").append(matchArtifactIncludes);
        sb.append(", matchArtifactExcludes=").append(matchArtifactExcludes);
        sb.append(", configPath=").append(configPath);
        sb.append(", excludedLocations=").append(excludedLocations);
        sb.append('}');
        return sb.toString();
    }

}
