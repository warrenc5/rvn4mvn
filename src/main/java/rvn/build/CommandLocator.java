package rvn.build;
import rvn.config.Config;
import rvn.project.ImportFinder;
import rvn.project.NVV;
import rvn.Rvn;
import rvn.Globals;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Resolves which build commands apply to a project, based on changed files
 * and configured command patterns. Extracted from {@link BuildIt}.
 *
 * @author wozza
 */
class CommandLocator {

    private final Logger log = LoggerFactory.getLogger(this.getClass());

    private static CommandLocator instance;

    static {
        // class initialisation is synchronised by the JVM, giving safe
        // one-time creation without double-checked locking
        instance = new CommandLocator();
    }

    static CommandLocator getInstance() {
        return instance;
    }

    private final ImportFinder iFinder;

    private CommandLocator() {
        this.iFinder = Rvn.getImportFinder();
    }

    private final static Pattern testRe = Pattern.compile("^.*src.test.java.(.*Test).java$");

    List<String> locateCommand(NVV nvv, Path path) {
        log.info("locating commands {}", nvv);
        List<String> commandList = new ArrayList<>();
        if (Globals.lastChangeFile != null && iFinder.isJava(Globals.lastChangeFile)) {
            String test = null;

            if (iFinder.isJavaTest(Globals.lastChangeFile)) {
                Matcher matcher = testRe.matcher(Globals.lastChangeFile.toAbsolutePath().toString());
                if (matcher.matches()) {
                    test = matcher.group(1).replaceAll("/".equals(File.separator) ? "/" : "\\\\", ".");
                } else {
                    try {
                        test = iFinder
                                .findImports(Globals.lastChangeFile).stream()
                                .filter(p -> iFinder.isJavaTest(p))
                                .map(p -> p.getFileName())
                                .map(p -> p.toString().substring(0, p.toString().length() - 5))
                                .collect(Collectors.joining(","));
                    } catch (IOException ex) {
                        log.error(ex.getMessage(), ex);
                    }
                }

                commandList.add(String.format("mvn test -Dtest=" + "%1$s", test));
                return commandList;
            }
        }
        Map<String, List<String>> commands = Config.getConfig(nvv).commands;
        commandList = commands.entrySet().stream().
                filter(e -> !e.getKey().equals("::"))
                .filter(e -> commandMatch(e.getKey(), nvv, path))
                .flatMap(e -> e.getValue().stream())
                .collect(Collectors.toList());
        log.info("commands for {} {}", nvv, commandList);

        if (commandList.isEmpty()) {
            // prefer the project config's own "::" default, fall back to the
            // global one when it is effectively empty
            List<String> defaults = Config.getConfig(nvv).commands.get("::");
            if (defaults == null || defaults.isEmpty()) {
                defaults = Globals.config.commands.get("::");
            }
            if (defaults != null && !defaults.isEmpty()) {
                commandList.addAll(defaults);
            } else {
                log.warn("No project commands or default commands, check your config has buildCommands for ::");
            }
        }

        return commandList;
    }

    private boolean commandMatch(String key, NVV nvv, Path path) {
        return Rvn.getProject().matchNVV(nvv, key) || (path != null && path.toString().matches(key)) || nvv.toString().matches(key);
    }
}