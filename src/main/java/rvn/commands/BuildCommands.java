package rvn.commands;
import rvn.project.NVV;

import static java.lang.Boolean.FALSE;
import static java.lang.Boolean.TRUE;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.stream.Collectors;

import static rvn.Globals.buildArtifact;
import static rvn.Globals.buildIndex;
import static rvn.Globals.buildPaths;
import static rvn.Globals.failMap;
import static rvn.Globals.futureMap;
import static rvn.Globals.lastBuild;
import static rvn.Globals.paths;
import static rvn.Globals.toBuild;
import static rvn.util.Ansi.ANSI_CYAN;
import static rvn.util.Ansi.ANSI_GREEN;
import static rvn.util.Ansi.ANSI_PURPLE;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.util.Ansi.ANSI_WHITE;
import static rvn.util.Util.prettyDuration;

import rvn.Globals;
import rvn.Rvn;

/**
 * Build control commands: stop, drain, rebuild, quit, project-number and
 * number-range build selection. Extracted from {@link Commands}.
 *
 * @author wozza
 */
class BuildCommands {

    static final String GROUP = "builds";
    static final String GROUP_DESCRIPTION = "Build control - stop, drain, rebuild, quit, numbers.";

    private static final Logger log = LoggerFactory.getLogger(BuildCommands.class);

    private final CommandContext ctx;

    BuildCommands(CommandContext ctx) {
        this.ctx = ctx;
    }

    /** the completion group candidate for this command container */
    CommandGroup group() {
        return new CommandGroup(GROUP, GROUP_DESCRIPTION);
    }

    CommandHandler stopCurrentBuild() {
        return new CommandHandler(GROUP, "stopCurrentBuild", "!", "!", "Stop the current build. Leave the build queue in place") {
            @Override
            public Boolean execute(String command) {
                if (command.equals("!")) {
                    ctx.buildIt().stopAllBuilds();
                    return TRUE;
                }
                return FALSE;
            }
        };
    }

    CommandHandler repeatLastChange() {
        return new CommandHandler(GROUP, "repeatLastChange", ".", ".", "Repeat last change that triggered a build.") {
            @Override
            public Boolean execute(String command) {
                if (command.equals(".")) {
                    NVV lastNvv = Rvn.getProject().lastNvv;
                    if (lastNvv != null) {
                        java.nio.file.Path path = Globals.buildArtifact.get(lastNvv);
                        String remove = ctx.hasher().hashes.remove(path.toString());
                        ctx.eventWatcher().processChange(lastNvv, true);
                    }
                    return TRUE;
                }
                return FALSE;
            }
        };
    }

    CommandHandler drainQueue() {
        return new CommandHandler(GROUP, "drainQueue", "!!", "!!", "Stop the current build. Drain out the build queue.") {
            @Override
            public Boolean execute(String command) {
                if (command.equals("!!")) {
                    Rvn.getBuildIt().stopAllBuilds();
                    return TRUE;
                }
                return FALSE;
            }
        };
    }

    CommandHandler listToBuild() {
        return new CommandHandler(GROUP, "listToBuild", "\\", "\\", "List yet to build list") {
            @Override
            public Boolean execute(String command) {
                if (command.trim().equals("\\")) {
                    log.info("{}", toBuild.stream()
                            .map(i -> String.format(
                            ANSI_GREEN + "%1$d " + ANSI_CYAN + "%2$s " + ANSI_PURPLE + "%3$s" + ANSI_RESET
                            + ANSI_WHITE + " %4$s",
                            buildIndex.indexOf(i), i.toString(), buildArtifact.get(i),
                            prettyDuration(Duration.between(
                                    lastBuild.getOrDefault(i, FileTime.from(Instant.now())).toInstant(),
                                    Instant.now()))))
                            .collect(Collectors.joining("," + System.lineSeparator(), "", "")));
                    if (toBuild.isEmpty()) {
                        log.info("all builds good");
                    }
                    return TRUE;
                }
                return FALSE;
            }
        };
    }

    CommandHandler buildAllToBuild() {
        return new CommandHandler(GROUP, "buildAllToBuild", "\\\\", "\\\\", "Build all yet to build list") {
            @Override
            public Boolean execute(String command) {
                if (command.trim().equals("\\\\")) {
                    //Globals.toBuild.stream().forEach(nvv -> Rvn.getBuildIt().build(nvv));
                    Rvn.getBuildIt().build(Globals.toBuild.toArray(new NVV[Globals.toBuild.size()]));
                    return TRUE;
                }
                return FALSE;
            }
        };
    }

    CommandHandler clearHashes() {
        return new CommandHandler(GROUP, "clearHashes", "##", "##", "Clear all hashes") {
            @Override
            public Boolean execute(String command) {
                if (command.trim().equals("##")) {

                    ctx.hasher().hashes.clear();
                    return TRUE;
                }
                return FALSE;
            }
        };
    }

    CommandHandler buildOutdated() {
        return new CommandHandler(GROUP, "buildOutdated", "#", "#", "Build all projects outdated by hashes") {
            @Override
            public Boolean execute(String command) {
                if (command.trim().equals("#")) {

                    ctx.hasher().hashes.forEach((k, v) -> {
                        try {
                            Rvn.getProject().processPath(k, true);
                        } catch (Exception ex) {
                            log.error("build {}", ex.getMessage());
                        }
                    });
                    return TRUE;
                }
                return FALSE;
            }
        };
    }

    CommandHandler rebuildFailed() {
        return new CommandHandler(GROUP, "rebuildFailed", "`", "`", "Rebuild all projects in fail map.") {
            @Override
            public Boolean execute(String command) {
                if (command.trim().equals("`")) {
                    // synchronizedMap requires synchronizing on the map when iterating
                    synchronized (Globals.failMap) {
                        Globals.failMap.entrySet().stream().filter(e -> e.getValue() != null).forEach(e -> {
                            Rvn.getBuildIt().build(e.getKey());
                        });
                    }
                    return TRUE;
                }
                return FALSE;
            }
        };
    }

    CommandHandler quit() {
        return new CommandHandler(GROUP, "quit", "q", "", "Stop all builds and exit.") {
            @Override
            public boolean matches(String command) {
                String cmd = command == null ? "" : command.trim();
                return cmd.equalsIgnoreCase("q")
                        || cmd.equalsIgnoreCase("quit")
                        || cmd.equalsIgnoreCase("exit")
                        || super.matches(command);
            }

            @Override
            public Boolean execute(String command) {
                log.info("blitzkreik");

                ctx.buildIt().stopAllBuilds();

                ctx.buildIt().executor.schedule(() -> {
                    System.exit(0);
                }, 1, TimeUnit.SECONDS);
                return TRUE;
            }
        };
    }

    CommandHandler proceedAll() {
        return new CommandHandler(GROUP, "proceedAll", "[enter]", "", "Proceed with all builds waiting.") {
            @Override
            public boolean matches(String command) {
                return command == null || command.trim().length() == 0 || super.matches(command);
            }

            @Override
            public Boolean execute(String command) {
                log.info("resubmitting all scheduled builds");

                futureMap.forEach((nvv, future) -> {
                    ctx.buildIt().executor.submit(() -> {
                        future.cancel(true);
                        futureMap.remove(nvv);
                        //buildIt.buildDe(nvv, nvv);
                        return null;
                    });
                });
                return TRUE;
            }
        };
    }

    CommandHandler buildByPath() {
        return new CommandHandler(GROUP, "buildByPath", "path", "/path/to/pom.xml",
                "Builds the project(s) for the given coordinate(s). Supports regexp.") {
            @Override
            public boolean matches(String command) {
                return (command != null && command.trim().contains("/")) || super.matches(command);
            }

            @Override
            public Boolean execute(String command) {
                    return paths.stream()
                            .filter(p -> (buildPaths.containsKey(p) && ctx.pathWatcher().match(p, command)))
                            .map(p -> {
                                Rvn.getHasher().hashes.remove(p.toString());
                                try {
                                    Globals.lastChangeFile = p;
                                    Rvn.getProject().processPath(p, true);
                                } catch (Exception ex) {
                                    log.warn("path {}", ex.getMessage());
                                }
                                return p;

                            }).iterator().hasNext();
            }
        };
    }

    CommandHandler buildNumbers() {
        return new CommandHandler(GROUP, "buildNumbers", "[:num: ]+", "100 101 102", "Builds the project(s) for the given project number in the given order.") {
            @Override
            public boolean matches(String command) {
                return (command != null && command.trim().matches("[0-9].*")) || super.matches(command);
            }

            @Override
            public Boolean execute(String command) {

                Iterator<? extends Object> it = Arrays.stream(command.split(" ")).filter(s -> s.trim().length() > 0).map(s -> s.trim()).map(s -> {
                    try {
                        return Integer.valueOf(s);
                    } catch (Exception x) {
                    }
                    return s;
                }).iterator();

                Integer i = null;
                Object o = null;
                StringBuilder cmd = new StringBuilder();
                List<NVV> nvvs = new ArrayList<>();
                NVV nvv = null;

                OUTER:
                while (it.hasNext()) {
                    o = it.next();

                    if (o instanceof Integer) {
                        i = (Integer) o;
                        if (nvv == null) {
                            nvv = Globals.buildIndex.get(i);
                            if (nvv != null && !it.hasNext()) {
                                nvvs.add(nvv);
                                nvv = null;
                                //buildIt.buildAllCommands(nvv);
                            } else {
                                nvvs.add(nvv);
                                nvv = null;
                                continue;
                            }
                        } else {
                            //buildIt.buildACommand(nvv, i); //FIX ME just build the project not the command --there is another handler to do this.
                        }
                        o = null;
                    } else if (o instanceof String) {
                        if (i == null) {
                            return FALSE;
                        }
                        cmd.append(o.toString());
                        INNER:
                        while (it.hasNext()) {
                            o = it.next();
                            if (o instanceof String) {
                                cmd.append(' ').append(o.toString());
                            } else if (o instanceof Integer) {
                                i = (Integer) o;
                                break OUTER;
                            }
                        }

                        if (nvv != null && cmd.length() > 0) {

                            ctx.buildIt().buildACommand(nvv, cmd.toString());
                            cmd = new StringBuilder();
                            i = null;
                        }

                    }
                }

                if (i != null && cmd.length() == 0) {
                    ctx.buildIt().build(nvvs.toArray(new NVV[nvvs.size()]));
                }

                log.debug("swallowing command");
                return TRUE;
            }
        };
    }

    CommandHandler numberRange() {
        return new NumberRangeCommand();
    }
}
