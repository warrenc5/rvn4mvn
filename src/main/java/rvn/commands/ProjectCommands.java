package rvn.commands;
import static rvn.util.Ansi.ANSI_PROJECT;
import static rvn.util.Ansi.ANSI_PATH;
import rvn.project.BuildStatus;
import rvn.project.Project;
import rvn.util.Display;
import rvn.project.NVV;

import static java.lang.Boolean.FALSE;
import static java.lang.Boolean.TRUE;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import rvn.Globals;
import rvn.Rvn;

import java.util.stream.Collectors;
import static java.util.stream.Collectors.toSet;
import static rvn.util.Ansi.ANSI_CYAN;
import static rvn.util.Ansi.ANSI_GREEN;
import static rvn.util.Ansi.ANSI_PURPLE;
import static rvn.util.Ansi.ANSI_RED;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.Globals.buildArtifact;
import static rvn.Globals.buildIndex;
import static rvn.Globals.projects;
import static rvn.Globals.toBuild;

/**
 * Coordinate and project selection commands: build by GAV, find missing
 * deps, list projects and groups. Extracted from {@link Commands}.
 *
 * @author wozza
 */
class ProjectCommands {

    static final String GROUP = "projects";
    static final String GROUP_DESCRIPTION = "Project selection - coordinates, paths, groups.";

    private static final Logger log = LoggerFactory.getLogger(ProjectCommands.class);

    private final CommandContext ctx;

    ProjectCommands(CommandContext ctx) {
        this.ctx = ctx;
    }

    /** the completion group candidate for this command container */
    CommandGroup group() {
        return new CommandGroup(GROUP, GROUP_DESCRIPTION);
    }

    CommandHandler missingDeps() {
        return new CommandHandler(GROUP, "missingDeps", "%[groupId]:[artifactId]:[version]:[classifier]", "%:test: mygroup:",
                "Shows missing deps for the project(s) for the given coordinate(s). Supports regexp. e.g. .*:test:.* or :test: ") {
            @Override
            public boolean matches(String command) {
                return (command != null && command.trim().startsWith("%")) || super.matches(command);
            }

            @Override
            public Boolean execute(String command) {

                    if (!command.startsWith("%")) {
                        return FALSE;
                    }

                    String nvv = command.substring(1);
                    if (Project.isNVV(nvv)) {
                        Set<NVV> keys = buildArtifact.keySet()
                                .stream()
                                .filter(n -> ctx.project().matchNVV(n, nvv)).collect(toSet());
                        List sortedKeys = new ArrayList(keys);
                        Collections.sort(sortedKeys);
                        log.info("selected {}", sortedKeys.toString().replaceAll(", ", "\n"));

                        Set<NVV> missing = keys.stream().flatMap(n -> projects.get(n).stream())
                                .map(n -> Rvn.getProject().resolveGAV(n))
                                //FIXME test if version match .filter(d -> (projects.containsKey(d) && !d.equalsExact(n)) || !projects.containsKey(n))
                                .filter(n -> !projects.containsKey(n))
                                .collect(toSet());

                        log.info("\nmissing {}", missing);

                        return TRUE;
                    }
                    return FALSE;
            }
        };
    }

    CommandHandler searchDependents() {
        return new CommandHandler(GROUP, "searchDependents", "&[groupId]:[artifactId]:[version]:[classifier]", ":test: mygroup:",
                "search for project(s) with the dependencies for the given coordinate(s). Supports regexp. e.g. .*:test:.* or :test: ") {
            @Override
            public boolean matches(String command) {
                return (command != null && command.trim().startsWith("&")) || super.matches(command);
            }

            @Override
            public Boolean execute(String command) {
                    if (command.startsWith("&")) {
                        ctx.project().updateIndex();
                        String dep = command.substring(1);

                        Set<NVV> selected = buildArtifact.entrySet().stream()
                                .map(e -> e.getKey())
                                .filter(nvv -> Rvn.getProject().projectDepends(nvv, dep))
                                .collect(Collectors.toSet());

                        selected.addAll(Rvn.getProject().findProjects(dep).collect(toSet()));

                        log.info("{}", selected.stream()
                                .sorted((nvv1, nvv2) -> Integer.compare(buildIndex.indexOf(nvv1), buildIndex.indexOf(nvv2)))
                                .map(Display::displayFunction)
                                .collect(Collectors.joining("," + System.lineSeparator(), "", "")));
                        ctx.pathWatcher().watchSummary();
                        return TRUE;
                    }
                    return FALSE;
            }
        };
    }

    CommandHandler buildCoordinates() {
        return new CommandHandler(GROUP, "buildCoordinates", "[groupId]:[artifactId]:[version]:[classifier]", ":test: mygroup:",
                "Builds the project(s) for the given coordinate(s). Supports regexp. e.g. .*:test:.* or :test: ") {
            @Override
            public boolean matches(String command) {
                return (command != null && Project.isNVV(command)) || super.matches(command);
            }

            @Override
            public Boolean execute(String command) {
                    if (Project.isNVV(command)) {
                        try {
                            ctx.buildIt().lock.acquire();
                            buildArtifact.keySet().stream().filter(n -> ctx.project().matchNVV(n, command)).forEach(n -> {
                                log.info("selected {}", n);
                                Globals.lastNvv = ctx.eventWatcher().processChangeImmediatley(n);
                            });
                            ctx.buildIt().lock.release();

                        } catch (InterruptedException ex) {
                            log.error(null, ex);
                        }
                        return TRUE;
                    }
                    return FALSE;
            }
        };
    }

    /**
     * Runs an arbitrary maven command for the selected project(s). The first
     * argument optionally selects the project(s): a build number range e.g.
     * 0-2,10, a coordinate regexp with a structural hint (leading ':' or at
     * least two ':') e.g. :test: or g:.*:v, or a path. Anything else - e.g.
     * a bare maven goal "versions:update-versions" - is treated as the
     * command itself against the last changed project.
     */
    CommandHandler runCommand() {
        return new CommandHandler(GROUP, "runCommand", "mvn|mvnd", "mvn 0-2 versions:update-versions -DuseSnapshots",
                "Runs the given maven command for project(s) selected by build number, coordinate regexp or path. Defaults to the last changed project. e.g. mvn versions:update-versions -DuseSnapshots") {
            @Override
            public boolean matches(String command) {
                if (command != null && isMvnVerbForm(command.trim())) {
                    return true;
                }
                return super.matches(command);
            }

            @Override
            public Boolean execute(String command) {
                String args = extractArgs(command, GROUP);
                if (args.isBlank()) {
                    log.warn("usage: mvn [buildNumber|:coordinate:|path] <maven command> e.g. mvn 0-2 versions:update-versions -DuseSnapshots");
                    return TRUE;
                }
                String[] parts = args.split("\\s+", 2);
                String first = parts[0];
                String rest = parts.length > 1 ? parts[1].trim() : "";

                List<NVV> selected;
                if (first.matches("[0-9][0-9,\\-]*")) {
                    selected = expandBuildNumbers(first);
                    if (selected.isEmpty()) {
                        log.warn("no projects matched {}", first);
                        return TRUE;
                    }
                } else if (isCoordinateSelector(first)) {
                    selected = buildArtifact.keySet().stream()
                            .filter(n -> ctx.project().matchNVV(n, first))
                            .collect(Collectors.toList());
                    if (selected.isEmpty()) {
                        log.warn("no projects matched {}", first);
                        return TRUE;
                    }
                } else if (looksLikePath(first)) {
                    selected = expandPathSelector(first);
                    if (selected.isEmpty()) {
                        log.warn("no projects matched {}", first);
                        return TRUE;
                    }
                } else {
                    // no selector - the whole args is the maven command against the last changed project
                    selected = new ArrayList<>();
                    if (Globals.lastNvv != null) {
                        selected.add(Globals.lastNvv);
                    } else {
                        log.warn("no last changed project - prefix the maven command with a selector (build number, coordinate or path)");
                        return TRUE;
                    }
                }

                // the build pipeline recognises and rewrites a literal "mvn "
                // invocation - normalise any "mvnd " back to "mvn "
                String cmd = rest.isEmpty() ? "-" : "mvn " + rest.replaceFirst("^mvnd\\s+", "");
                try {
                    ctx.buildIt().lock.acquire();
                    selected.stream()
                            .sorted((nvv1, nvv2) -> Integer.compare(buildIndex.indexOf(nvv1), buildIndex.indexOf(nvv2)))
                            .forEach(nvv -> {
                                log.info("selected {}", nvv);
                                ctx.buildIt().buildACommand(nvv, cmd);
                            });
                    ctx.buildIt().lock.release();
                } catch (InterruptedException ex) {
                    log.error(null, ex);
                    Thread.currentThread().interrupt();
                }
                return TRUE;
            }
        };
    }

    /** true when the command is invoked by the mvn or mvnd verb e.g. "mvn 0-2 versions:..." */
    private static boolean isMvnVerbForm(String cmd) {
        int sp = cmd.indexOf(' ');
        String first = sp < 0 ? cmd : cmd.substring(0, sp);
        return first.equalsIgnoreCase("mvn") || first.equalsIgnoreCase("mvnd");
    }

    /** strip any group prefix and the leading verb/name token, leaving the selector + args */
    static String extractArgs(String command, String group) {
        if (command == null) {
            return "";
        }
        String cmd = command.trim();
        if (cmd.toLowerCase().startsWith(group.toLowerCase())) {
            cmd = cmd.substring(group.length()).trim();
        }
        int sp = cmd.indexOf(' ');
        return sp < 0 ? "" : cmd.substring(sp + 1).trim();
    }

    /**
     * A coordinate selector needs a structural hint so that a bare maven goal
     * e.g. "versions:update-versions" (a single ':') is not mistaken for one:
     * require a leading ':' or at least two ':' separators.
     */
    static boolean isCoordinateSelector(String token) {
        return token.startsWith(":") || token.chars().filter(c -> c == ':').count() >= 2;
    }

    static boolean looksLikePath(String token) {
        return token.startsWith("/") || token.startsWith("~") || token.startsWith(".") || token.contains("/");
    }

    /** expand a comma separated build number range e.g. "0,2-4,5-" against the build index */
    static List<NVV> expandBuildNumbers(String token) {
        List<NVV> nvvs = new ArrayList<>();
        for (String part : token.split(",")) {
            if (part.isEmpty()) {
                continue;
            }
            if (!part.matches("\\d*-\\d*|\\d+")) {
                log.warn("not a build number range {}", part);
                continue;
            }
            int start, end;
            if (part.startsWith("-")) {
                // "-N" - from the first project up to N
                start = 0;
                end = part.length() > 1 ? Integer.parseInt(part.substring(1)) : Integer.MAX_VALUE;
            } else if (part.endsWith("-")) {
                // "N-" - from N to the last project
                start = Integer.parseInt(part.substring(0, part.length() - 1));
                end = Integer.MAX_VALUE;
            } else if (part.contains("-")) {
                String[] range = part.split("-");
                start = Integer.parseInt(range[0]);
                end = Integer.parseInt(range[1]);
            } else {
                start = end = Integer.parseInt(part);
            }
            if (end >= buildIndex.size()) {
                if (start >= buildIndex.size()) {
                    log.warn("not enough projects max is {}", buildIndex.size());
                }
                end = buildIndex.size() - 1;
            }
            for (int i = start; i <= end && i < buildIndex.size(); i++) {
                NVV nvv = buildIndex.get(i);
                if (nvv != null && !nvvs.contains(nvv)) {
                    nvvs.add(nvv);
                }
            }
        }
        return nvvs;
    }

    /** a pom file selects that project; a directory selects the projects beneath it */
    static List<NVV> expandPathSelector(String token) {
        String expanded = token.startsWith("~") ? Globals.userHome + token.substring(1) : token;
        Path sel = Paths.get(expanded).toAbsolutePath().normalize();
        if (Files.isRegularFile(sel)) {
            return buildArtifact.entrySet().stream()
                    .filter(e -> e.getValue() != null && e.getValue().toAbsolutePath().normalize().equals(sel))
                    .map(e -> e.getKey())
                    .collect(Collectors.toList());
        }
        return buildArtifact.entrySet().stream()
                .filter(e -> e.getValue() != null && e.getValue().toAbsolutePath().normalize().startsWith(sel))
                .map(e -> e.getKey())
                .collect(Collectors.toList());
    }

    CommandHandler dumpFile() {
        return new CommandHandler(GROUP, "dumpFile", "path", "/tmp/to/fail.out", "Dump the file to stdout.") {
            @Override
            public boolean matches(String command) {
                return (command != null && command.trim().endsWith(".out")) || super.matches(command);
            }

            @Override
            public Boolean execute(String command) {
            if (command.endsWith(".out")) {
                if (Files.exists(Paths.get(command))) {
                    try {
                        ctx.rvn().writeFileToStdout(Paths.get(command).toFile());
                    } catch (Exception ex) {
                        log.warn("path out {}", ex.getMessage());

                    }
                }
                return TRUE;
            }
            return FALSE;
            }
        };
    }

    CommandHandler listGroups() {
        return new CommandHandler(GROUP, "listGroups", "~~", "~~",
                "List unique most specific groups") {
            @Override
            public Boolean execute(String command) {
                    if (command.equals("~~")) {
                        ctx.project().updateIndex();

                        Set<String> selected = buildArtifact.keySet().stream()
                                .map(nvv -> nvv.vendor)
                                .filter(vendor -> !buildArtifact.keySet().stream().anyMatch(nvv2
                                -> !nvv2.vendor.equals(vendor) && nvv2.vendor.startsWith(vendor)
                        ))
                                .collect(Collectors.toSet());

                        log.info("{}", selected.stream()
                                .sorted((s1, s2) -> s1.compareTo(s2))
                                .collect(Collectors.joining("," + System.lineSeparator(), "", "")));
                        ctx.pathWatcher().watchSummary();
                        return TRUE;
                    }
                    return FALSE;
            }
        };
    }

    CommandHandler showParent() {
        return new CommandHandler(GROUP, "showParent", "<", "<[groupId]:[artifactId]:[version]:[classifier]",
                "Show the parent coordinate(s) of the matching project(s). Supports regexp. e.g. .*:test:.*") {
            @Override
            public boolean matches(String command) {
                return (command != null && command.trim().startsWith("<")) || super.matches(command);
            }

            @Override
            public Boolean execute(String command) {
                    // accept "<expr>", "showParent expr" and bare "showParent"
                    String re = matchesNameForm(command) ? normalize(command) : command;
                    re = re == null ? "" : re.trim();
                    if (re.startsWith("<")) {
                        re = re.substring(1);
                    }
                    if (re.isBlank()) {
                        re = ".*";
                    }
                    if (!re.startsWith("^")) {
                        re = ".*" + re;
                    }
                    if (!re.endsWith("$")) {
                        re = re + ".*";
                    }

                    final String match = re;
                    ctx.project().updateIndex();

                    List<NVV> selected = buildArtifact.entrySet().stream()
                            .filter(e -> ctx.project().matchNVV(e.getKey(), match))
                            .map(e -> e.getKey())
                            .collect(Collectors.toList());

                    log.info("{}", selected.stream()
                            .sorted((nvv1, nvv2) -> Integer.compare(buildIndex.indexOf(nvv1), buildIndex.indexOf(nvv2)))
                            .map(nvv -> String.format(
                                    ANSI_GREEN + "%1$d " + ANSI_CYAN + "%2$s " + ANSI_RESET + " parent " + ANSI_PURPLE + "%3$s" + ANSI_RESET,
                                    buildIndex.indexOf(nvv), nvv, parentChain(nvv)))
                            .collect(Collectors.joining("," + System.lineSeparator(), "", "")));
                    ctx.pathWatcher().watchSummary();
                    return TRUE;
            }
        };
    }

    /** the parent chain for the given project - "none" when it has no parent */
    private String parentChain(NVV nvv) {
        StringBuilder sb = new StringBuilder();
        Set<NVV> seen = new java.util.HashSet<>();
        NVV parent = Globals.parent.get(nvv);
        if (parent == null) {
            parent = nvv.parent;
        }
        while (parent != null && seen.add(parent)) {
            if (sb.length() > 0) {
                sb.append(" -> ");
            }
            sb.append(parent);
            java.nio.file.Path path = buildArtifact.get(parent);
            if (path != null) {
                sb.append(" (").append(path).append(")");
            }
            NVV next = Globals.parent.get(parent);
            parent = next != null ? next : parent.parent;
        }
        return sb.length() == 0 ? "none" : sb.toString();
    }

    CommandHandler listProjects() {
        return new CommandHandler(GROUP, "listProjects", "~", "~[?:test:|#]",
                "List known project(s) matching coordinate or path expression.") {
            @Override
            public boolean matches(String command) {
                return (command != null && command.trim().startsWith("~") && !command.trim().startsWith("~~")) || super.matches(command);
            }

            @Override
            public Boolean execute(String command) {
                    // accept "listProjects <expr>" as well as "~<expr>"
                    String cmd = matchesNameForm(command) ? "~" + normalize(command) : command;
                    if (cmd.startsWith("~") && !cmd.startsWith("~~")) {
                        ctx.project().updateIndex();
                        String re = cmd.substring(1);
                        if (re.toString().isBlank()) {
                            re = ".*";
                        }

                        if (!re.startsWith("^")) {
                            re = ".*" + re;
                        }
                        if (!re.endsWith("$")) {
                            re = re + ".*";
                        }

                        final String match = re;

                        List<NVV> selected = buildArtifact.entrySet().stream()
                                .filter(e -> ctx.project().matchNVV(e.getKey(), match) || ctx.pathWatcher().match(e.getValue(), match)).map(e -> e.getKey()).collect(Collectors.toList());

                        log.info("{}", selected.stream()
                                .sorted((nvv1, nvv2) -> Integer.compare(buildIndex.indexOf(nvv1), buildIndex.indexOf(nvv2)))
                                .map(i -> BuildStatus.listLine(i, buildArtifact.get(i)))
                                .collect(Collectors.joining(System.lineSeparator(), "", "")));
                        ctx.pathWatcher().watchSummary();
                        return TRUE;
                    }
                    return FALSE;
            }
        };
    }
}
