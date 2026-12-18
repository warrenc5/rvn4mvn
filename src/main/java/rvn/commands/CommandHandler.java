package rvn.commands;
import rvn.project.NVV;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import rvn.Globals;
import rvn.watcher.PathWatcher;
import rvn.Rvn;
import static rvn.util.Ansi.ANSI_BOLD;
import static rvn.util.Ansi.ANSI_ITALIC;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.util.Ansi.ANSI_WHITE;

/**
 * A single interactive command. The group and name identify it for help and
 * tab completion, the verb is the shortcut the user types, the format is an
 * example and the description explains what it does.
 *
 * Subclasses supply the behaviour via {@link #execute(String)} and may
 * override {@link #matches(String)} when the command grammar is richer
 * than a literal verb.
 *
 * @author wozza
 */
public abstract class CommandHandler {

    final String group;
    final String name;
    final String verb;
    final String format;
    final String description;
    private Logger log = LoggerFactory.getLogger(this.getClass());

    public CommandHandler(String group, String name, String verb, String format, String description) {
        this.group = group;
        this.name = name;
        this.verb = verb;
        this.format = format;
        this.description = description;
    }

    /**
     * Does this command handle the given command? The default matches when
     * the command is the verb (ignoring case), or the command starts with
     * the group and the next word is the name e.g. builds quit. Commands
     * with a richer grammar override this and should call
     * {@code super.matches(command)} as a fallback so the group-name form
     * keeps working.
     */
    public boolean matches(String command) {
        String cmd = command == null ? "" : command.trim();
        if (verb != null && cmd.equalsIgnoreCase(verb)) {
            return true;
        }
        if (matchesNameForm(cmd)) {
            return true;
        }
        return startsWithGroupThenName(cmd);
    }

    /** true when the command is invoked by its name, e.g. "listProjects .*:jdocbook" */
    public boolean matchesNameForm(String command) {
        if (name == null || name.isEmpty() || command == null) {
            return false;
        }
        String cmd = command.trim();
        int sp = cmd.indexOf(' ');
        String first = sp < 0 ? cmd : cmd.substring(0, sp);
        return first.equalsIgnoreCase(name);
    }

    /**
     * When the command is invoked as "name args" returns the arguments after
     * the name, otherwise the command itself - execute can then treat both
     * invocation forms uniformly.
     */
    public String normalize(String command) {
        if (command == null) {
            return null;
        }
        String cmd = command.trim();
        if (!matchesNameForm(cmd)) {
            return command;
        }
        int sp = cmd.indexOf(' ');
        return sp < 0 ? "" : cmd.substring(sp + 1).trim();
    }

    /** true when the command starts with the group and the next word is the name */
    protected boolean startsWithGroupThenName(String command) {
        if (group == null || group.isEmpty()) {
            return false;
        }
        String cmd = command.toLowerCase();
        if (!cmd.startsWith(group.toLowerCase())) {
            return false;
        }
        String rest = cmd.substring(group.length()).trim();
        return name != null && !name.isEmpty() && rest.toLowerCase().startsWith(name.toLowerCase());
    }

    /** the command behaviour - invoked by {@link #apply(String)} once it matches */
    public abstract Boolean execute(String command);

    /** if matches then execute */
    public final Boolean apply(String command) {
        if (matches(command)) {
            Boolean applied = execute(command);
            if (Boolean.TRUE.equals(applied)) {
                // same styling as the help table: name bold white, description italic
                log.info("handled by " + ANSI_BOLD + ANSI_WHITE + name + ANSI_RESET + " " + ANSI_ITALIC + description + ANSI_RESET);
            }
            return applied;
        }
        return false;
    }

    /** Formatted help table for this command alone. */
    public String help() {
        return HelpFormatter.table(List.of(this));
    }

    /**
     * Tab completion candidates for the given input. The default provides the
     * group, name and verb (shortcut) tokens, plus project coordinates,
     * build index numbers and watched files where this command's verb or
     * format indicates they apply. Override to add command specific
     * completions.
     */
    public List<String> completions(String input) {
        List<String> candidates = new ArrayList<>();
        String prefix = input == null ? "" : input;

        if (isNvvPattern()) {
            addNvvCompletions(candidates, prefix);
        }
        if (takesBuildIndex()) {
            addBuildIndexCompletions(candidates, prefix);
        }
        if (takesPath()) {
            addWatchedFileCompletions(candidates, prefix);
        }
        return candidates;
    }

    /** true when the verb is a coordinate pattern e.g. [groupId]:[artifactId]:... */
    protected boolean isNvvPattern() {
        return verb != null && (verb.contains("[groupId]")
                || verb.contains("[artifactId]")
                || verb.contains("[version]")
                || verb.contains("[classifier]"));
    }

    /** true when the command takes a project/build index number */
    protected boolean takesBuildIndex() {
        return takesNumber(verb) || takesNumber(format);
    }

    private static boolean takesNumber(String s) {
        return s != null && (s.contains("{buildIndex}") || s.contains("num"));
    }

    /** true when the command takes a path */
    protected boolean takesPath() {
        return (verb != null && verb.contains("path")) || (format != null && format.contains("path"));
    }

    protected static void addIfPrefix(List<String> candidates, String prefix, String token) {
        if (token != null && !token.isEmpty()
                && token.toLowerCase().startsWith(prefix.toLowerCase())
                && !candidates.contains(token)) {
            candidates.add(token);
        }
    }

    /** project coordinates matching the given partial coordinate pattern */
    protected void addNvvCompletions(List<String> candidates, String prefix) {
        String needle = prefix.replaceAll("^[^A-Za-z0-9]+", "");
        if (Globals.buildIndex == null) {
            return;
        }
        String lead = shortcutLead();
        for (NVV nvv : Globals.buildIndex) {
            if (nvv == null) {
                continue;
            }
            String gav = nvv.toString();
            if (!gav.isEmpty() && (needle.isEmpty() || gav.toLowerCase().contains(needle.toLowerCase()))) {
                addIfPrefix(candidates, "", lead + gav);
            }
        }
    }

    /**
     * The shortcut character a pattern verb is typed with e.g. % or ~.
     * Candidates are prefixed with it so the line reader's own prefix
     * filtering matches what the user has typed.
     */
    private String shortcutLead() {
        if (verb == null || verb.isEmpty()) {
            return "";
        }
        char c = verb.charAt(0);
        return (!Character.isLetterOrDigit(c) && c != '[') ? String.valueOf(c) : "";
    }

    /** project index numbers 0..buildIndex.size()-1 */
    protected void addBuildIndexCompletions(List<String> candidates, String prefix) {
        int max = Globals.buildIndex == null ? 0 : Globals.buildIndex.size();
        for (int i = 0; i < max; i++) {
            addIfPrefix(candidates, prefix, Integer.toString(i));
        }
    }

    /** files the watcher is aware of that map to a project NVV */
    protected void addWatchedFileCompletions(List<String> candidates, String prefix) {
        if (Globals.paths != null) {
            for (Path path : Globals.paths) {
                addProjectPath(candidates, prefix, path);
            }
        }
        PathWatcher watcher = Rvn.getPathWatcher();
        if (watcher != null && watcher.keyPath != null) {
            for (Path path : watcher.keyPath.values()) {
                addProjectPath(candidates, prefix, path);
            }
        }
    }

    /** only add the path when a known project NVV points at it */
    private static void addProjectPath(List<String> candidates, String prefix, Path path) {
        if (path == null || Globals.projects == null) {
            return;
        }
        for (NVV nvv : Globals.projects.keySet()) {
            if (path.equals(nvv.path)) {
                addPath(candidates, prefix, path);
                return;
            }
        }
    }

    private static void addPath(List<String> candidates, String prefix, Path path) {
        if (path == null) {
            return;
        }
        String value = path.toString();
        if (!value.isEmpty() && value.toLowerCase().startsWith(prefix.toLowerCase()) && !candidates.contains(value)) {
            candidates.add(value);
        }
    }

    /**
     * Config file path candidates - those already in use plus any config file
     * (per {@link Globals#configFileNames}) found in a location directory or
     * one of its ancestors. Globs and non-existent locations are skipped.
     */
    protected void addConfigFileCompletions(List<String> candidates, String prefix) {
        if (Globals.configs != null) {
            for (Path path : Globals.configs) {
                addPath(candidates, prefix, path);
            }
        }
        if (Globals.locations == null || Globals.configFileNames == null) {
            return;
        }
        for (String location : Globals.locations) {
            if (location == null || location.isEmpty() || location.contains("*") || location.contains("?")) {
                continue;
            }
            String expanded = location.startsWith("~") ? Globals.userHome + location.substring(1) : location;
            Path dir = Paths.get(expanded).toAbsolutePath().normalize();
            for (Path p = dir; p != null; p = p.getParent()) {
                for (String name : Globals.configFileNames) {
                    Path candidate = p.resolve(name);
                    if (Files.isRegularFile(candidate)) {
                        addPath(candidates, prefix, candidate);
                    }
                }
            }
        }
    }
}
