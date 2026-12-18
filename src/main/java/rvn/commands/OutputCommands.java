package rvn.commands;
import rvn.project.NVV;

import static java.lang.Boolean.FALSE;
import static java.lang.Boolean.TRUE;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Iterator;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import static rvn.util.Ansi.ANSI_CYAN;
import static rvn.util.Ansi.ANSI_GREEN;
import static rvn.util.Ansi.ANSI_PURPLE;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.Globals.buildArtifact;
import static rvn.Globals.buildIndex;
import static rvn.Globals.failMap;
import static rvn.Globals.lastFile;
import static rvn.Globals.logs;
import rvn.config.Config;
import rvn.Globals;
import rvn.Rvn;

/**
 * Output viewing commands: hide/show output, dump logs and fail-map
 * entries. Extracted from {@link Commands}.
 *
 * @author wozza
 */
class OutputCommands {

    static final String GROUP = "outputs";
    static final String GROUP_DESCRIPTION = "Output viewing - hide/show output, fail map, logs.";

    private static final Logger log = LoggerFactory.getLogger(OutputCommands.class);

    private final CommandContext ctx;

    OutputCommands(CommandContext ctx) {
        this.ctx = ctx;
    }

    /** the completion group candidate for this command container */
    CommandGroup group() {
        return new CommandGroup(GROUP, GROUP_DESCRIPTION);
    }

    CommandHandler hideOutput() {
        return new CommandHandler(GROUP, "hideOutput", "- {buildIndex}", "- 1", "Hide the output.") {
            @Override
            public boolean matches(String command) {
                return (command != null && command.matches("^-\\s?[0-9]?$")) || super.matches(command);
            }

            @Override
            public Boolean execute(String command) {
                return new SimpleCommand("^-\\s?([0-9]?)$") {

                    public Boolean configure(Iterator<String> i) throws Exception {
                        if (!i.hasNext()) {
                            return FALSE;
                        }

                        i.next();
                        if (i.hasNext()) {
                            NVV nvv = ctx.project().forProjectIndex(i.next());
                            Config.of(nvv).showOutputMap.put(nvv, FALSE);
                            log.warn("hiding output for {}", nvv);
                            return TRUE;
                        } else {
                            Globals.config.showOutput = false;
                            log.info((Globals.config.showOutput) ? "showing output" : "hiding output");
                            return TRUE;
                        }
                    }
                }.apply(command);
            }
        };
    }

    CommandHandler showOutput() {
        return new CommandHandler(GROUP, "showOutput", "+ {buildIndex}", "+ 1", "Show the output.") {
            @Override
            public boolean matches(String command) {
                return (command != null && command.matches("^\\+\\s?[0-9]?$")) || super.matches(command);
            }

            @Override
            public Boolean execute(String command) {
                return new SimpleCommand("^\\+\\s?([0-9]?)$") {

                    public Boolean configure(Iterator<String> i) throws Exception {
                        if (!i.hasNext()) {
                            return FALSE;
                        }

                        i.next();

                        if (i.hasNext()) {
                            NVV nvv;
                            Globals.config.showOutputMap.put(nvv = ctx.project().forProjectIndex(i.next()), TRUE);
                            log.warn("showing output for {}", nvv);
                            return TRUE;
                        } else {
                            Globals.config.showOutput = true;
                            log.info((Globals.config.showOutput) ? "showing output" : "hiding output");
                            return TRUE;
                        }
                    }
                }.apply(command);
            }
        };
    }

    CommandHandler showLastOutput() {
        return new CommandHandler(GROUP, "showLastOutput", "_", "_ [buildNumber|:coordinate:|path]",
                "Show the last output passed or failed. With a selector shows the failed output for the selected project(s).") {
            @Override
            public boolean matches(String command) {
                if (command != null && isUnderscoreVerbForm(command.trim())) {
                    return true;
                }
                return super.matches(command);
            }

            @Override
            public Boolean execute(String command) {
                String args = ProjectCommands.extractArgs(command, GROUP);
                if (args.isBlank()) {
                    if (!logs.isEmpty()) {
                        // most recent entry; CopyOnWriteArrayList.remove(int) is
                        // safe unlike COW iterator remove() which always throws
                        Path last = logs.remove(logs.size() - 1);
                        try {
                            ctx.rvn().writeFileToStdout(last);
                        } catch (IOException ex) {
                            log.info("show {}", ex.getMessage());
                        }
                    }
                    return TRUE;
                }
                // selector form - show the failed output for the selected project(s)
                String[] parts = args.split("\\s+", 2);
                String first = parts[0];
                List<NVV> selected;
                if (first.matches("[0-9][0-9,\\-]*")) {
                    selected = ProjectCommands.expandBuildNumbers(first);
                } else if (ProjectCommands.isCoordinateSelector(first)) {
                    selected = buildArtifact.keySet().stream()
                            .filter(n -> ctx.project().matchNVV(n, first))
                            .collect(Collectors.toList());
                } else if (ProjectCommands.looksLikePath(first)) {
                    selected = ProjectCommands.expandPathSelector(first);
                } else {
                    log.warn("unrecognised selector {}", first);
                    return TRUE;
                }
                if (selected.isEmpty()) {
                    log.warn("no projects matched {}", first);
                    return TRUE;
                }
                selected.stream()
                        .sorted((nvv1, nvv2) -> Integer.compare(buildIndex.indexOf(nvv1), buildIndex.indexOf(nvv2)))
                        .forEach(nvv -> {
                            Path fail = failMap.get(nvv);
                            try {
                                if (fail != null && Files.exists(fail)) {
                                    ctx.rvn().writeFileToStdout(fail);
                                } else {
                                    log.warn("no failed output for {}", nvv);
                                }
                            } catch (IOException ex) {
                                log.warn("show {}", ex.getMessage());
                            }
                        });
                return TRUE;
            }
        };
    }

    /** true when the command is invoked by the _ verb e.g. "_ 0-2" */
    private static boolean isUnderscoreVerbForm(String cmd) {
        int sp = cmd.indexOf(' ');
        String first = sp < 0 ? cmd : cmd.substring(0, sp);
        return first.equals("_");
    }

    CommandHandler showLastFailed() {
        return new CommandHandler(GROUP, "showLastFailed", "|", "|", "Show the last failed output.") {
            @Override
            public Boolean execute(String command) {
                if (command.equals("|")) {
                    try {
                        ctx.rvn().writeFileToStdout(lastFile);
                    } catch (IOException ex) {
                        log.info("show last {}", ex.getMessage());
                    }
                    return TRUE;
                }
                return FALSE;
            }
        };
    }

    CommandHandler showFailMap() {
        return new CommandHandler(GROUP, "showFailMap", ">", ">", "Show the fail map for the current project set.") {
            @Override
            public Boolean execute(String command) {
                if (command.equals(">")) {
                    // only the currently watched projects - the persisted fail
                    // map may hold entries from previous runs or removed projects
                    buildArtifact.keySet().stream()
                            .filter(nvv -> failMap.get(nvv) != null)
                            .sorted((nvv1, nvv2) -> Integer.compare(buildIndex.indexOf(nvv1), buildIndex.indexOf(nvv2)))
                            .forEach(nvv -> {
                                log.info(ANSI_GREEN + "{} " + ANSI_CYAN + "{} " + ANSI_PURPLE + "{}" + ANSI_RESET, buildIndex.indexOf(nvv), nvv, failMap.get(nvv));
                            });
                    return TRUE;
                }
                return FALSE;
            }
        };
    }

    CommandHandler showFailEntry() {
        return new CommandHandler(GROUP, "showFailEntry", ">[0-9]", ">1", "Show the fail map entry.") {
            @Override
            public boolean matches(String command) {
                return (command != null && command.matches(">[0-9]+")) || super.matches(command);
            }

            @Override
            public Boolean execute(String command) {
                if (command.matches(">[0-9]+")) {
                    Integer i = Integer.valueOf(command.substring(1));
                    NVV nvv = Globals.buildIndex.get(i);
                    Path fail = Globals.failMap.get(nvv);
                    try {
                        ctx.rvn().writeFileToStdout(fail);
                    } catch (IOException ex) {
                        log.warn("show fail {}", ex.getMessage());
                    }
                    return TRUE;
                }
                return FALSE;
            }
        };
    }

    CommandHandler dumpFirstFail() {
        return new CommandHandler(GROUP, "dumpFirstFail", ">>", ">>", "Dump the first entry in the fail map.") {
            @Override
            public Boolean execute(String command) {
                if (command.equals(">>")) {
                    // synchronizedMap requires synchronizing on the map when iterating
                    synchronized (failMap) {
                        failMap.entrySet().stream().findFirst().ifPresent(e -> {
                            if (Files.exists(e.getValue())) {
                                try {
                                    ctx.rvn().writeFileToStdout(e.getValue());
                                } catch (Exception ex) {
                                    log.warn("dump first {}", ex.getMessage());
                                }
                            }
                        });
                    }
                    return TRUE;
                }
                return FALSE;
            }
        };
    }
}
