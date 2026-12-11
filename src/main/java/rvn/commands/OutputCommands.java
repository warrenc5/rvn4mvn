package rvn.commands;
import rvn.project.NVV;

import static java.lang.Boolean.FALSE;
import static java.lang.Boolean.TRUE;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Iterator;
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
        return new CommandHandler(GROUP, "showLastOutput", "_", "_", "Show the last output passed or failed.") {
            @Override
            public Boolean execute(String command) {
                if (command.equals("_")) {
                    Iterator<Path> it = logs.iterator();
                    Path last = null;
                    try {
                        if (it.hasNext()) {
                            last = it.next();
                            ctx.rvn().writeFileToStdout(last);
                        }
                    } catch (IOException ex) {
                        log.info("show {}", ex.getMessage());
                    } finally {
                        if (last != null) {
                            it.remove();
                        }
                    }
                    return TRUE;
                }
                return FALSE;
            }
        };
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
        return new CommandHandler(GROUP, "showFailMap", ">", ">", "Show the fail map.") {
            @Override
            public Boolean execute(String command) {
                if (command.equals(">")) {
                    Globals.index.stream().filter(nvv -> failMap.containsKey(nvv)).filter(nvv -> failMap.get(nvv) != null)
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
