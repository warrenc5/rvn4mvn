package rvn.commands;
import rvn.project.Project;
import rvn.util.Display;
import rvn.project.NVV;

import static java.lang.Boolean.FALSE;
import static java.lang.Boolean.TRUE;
import java.nio.file.Files;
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
                                .map(i -> String.format(((toBuild.indexOf(i)) >= 0 ? (ANSI_RED + "*") : " ")
                                + ANSI_GREEN + "%1$d " + ANSI_CYAN + "%2$s " + ANSI_PURPLE + "%3$s" + ANSI_RESET,
                                buildIndex.indexOf(i), i, buildArtifact.get(i)))
                                .collect(Collectors.joining("," + System.lineSeparator(), "", "")));
                        ctx.pathWatcher().watchSummary();
                        return TRUE;
                    }
                    return FALSE;
            }
        };
    }
}
