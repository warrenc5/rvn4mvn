package rvn.commands;
import rvn.project.NVV;

import static java.lang.Boolean.FALSE;
import static java.lang.Boolean.TRUE;
import java.time.Duration;
import java.util.Iterator;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.stream.Collectors;
import static java.util.stream.Collectors.toList;
import static rvn.util.Ansi.ANSI_CYAN;
import static rvn.util.Ansi.ANSI_GREEN;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.util.Ansi.ANSI_WHITE;
import rvn.config.Config;
import rvn.Globals;
import rvn.Rvn;

/**
 * Configuration commands: reload config, show config, list build commands
 * and set timeouts. Extracted from {@link Commands}.
 *
 * @author wozza
 */
class ConfigCommands {

    static final String GROUP = "configs";
    static final String GROUP_DESCRIPTION = "Configuration - reload, show, timeouts.";

    private static final Logger log = LoggerFactory.getLogger(ConfigCommands.class);

    private final CommandContext ctx;

    ConfigCommands(CommandContext ctx) {
        this.ctx = ctx;
    }

    /** the completion group candidate for this command container */
    CommandGroup group() {
        return new CommandGroup(GROUP, GROUP_DESCRIPTION);
    }

    CommandHandler reload() {
        return new CommandHandler(GROUP, "reload", "@", "@", "Reload the configuration file and rescan filesystem.") {
            @Override
            public Boolean execute(String command) {
                if (command.equals("@")) {
                    try {
                        Globals.config.init();
                        Rvn.getConfigFactory().reloadConfiguration();
                        Rvn.getPathWatcher().run();
                    } catch (Exception ex) {
                        log.warn("reload {}", ex.getMessage());
                    }
                    return TRUE;
                }
                return FALSE;
            }
        };
    }

    CommandHandler showConfig() {
        return new CommandHandler(GROUP, "showConfig", "@@", "@@", "Show the configuration files.") {
            @Override
            public Boolean execute(String command) {
                if (command.equals("@@")) {
                    try {
                        log.info("{}", Globals.config);
                        Globals.baseConfig.forEach((k, v) -> log.info("{}={}", k, v));
                    } catch (Exception ex) {
                        log.warn("show {}", ex.getMessage());
                    }
                    return TRUE;
                }
                return FALSE;
            }
        };
    }

    CommandHandler listCommands() {
        return new CommandHandler(GROUP, "listCommands", "=", "=:test:", "List build commands for project") {
            @Override
            public boolean matches(String command) {
                return (command != null && command.trim().startsWith("=")) || super.matches(command);
            }

            @Override
            public Boolean execute(String command) {
                // accept "listCommands <arg>" as well as "=<arg>"
            String command1 = matchesNameForm(command) ? "=" + normalize(command) : command;
            if (command1.startsWith("=")) {
                Config config = null;
                String arg = command1.substring(1);
                try {
                    int index = Integer.parseInt(arg);
                    NVV project = Globals.buildIndex.get(index);
                    if (project != null) {
                        arg = project.toString();
                        config = Config.of(project);
                    }

                } catch (IndexOutOfBoundsException x) {
                } catch (NumberFormatException x) {
                }
                final Config config2 = config;
                final String arg2 = arg;
                //TODO: make config based somehow.
                var shortList = Globals.config.commands.keySet().stream()
                        .filter(
                                i -> ctx.project().matchNVV(i, arg2)
                        ).collect(toList());

                var l = new AtomicLong();

                log.info("global commands\n{}", shortList.stream().map(i -> String.format(ANSI_CYAN + "%1$s " + ANSI_RESET + "%2$s" + ANSI_RESET, i,
                        Globals.config.commands.get(i).stream()
                                .map(c -> String.format(ANSI_GREEN + "%1$s " + ANSI_WHITE + "    %2$s" + ANSI_RESET, l.getAndIncrement(), c))
                                .collect(Collectors.joining("," + System.lineSeparator(),
                                        System.lineSeparator(), ""))))
                        .collect(Collectors.joining("," + System.lineSeparator(), "", System.lineSeparator())));

                //FIXME: config.commands NPE
                if (arg.isEmpty()) {
                    return TRUE;
                }

                shortList.clear();
                if (config != null && config.commands != null) {
                    shortList = config.commands.keySet().stream()
                            .filter(i -> ctx.project().matchNVV(i, arg2)).collect(toList());
                }

                l.set(0);

                if (shortList.isEmpty()) {
                    log.info("no commands found for " + ANSI_CYAN + "{} " + ANSI_RESET, arg);
                    return TRUE;
                }
                log.info(shortList.stream().map(i -> String.format(ANSI_CYAN + "%1$s " + ANSI_RESET + "%2$s" + ANSI_RESET, i,
                        config2.commands.get(i).stream()
                                .map(c -> String.format(ANSI_GREEN + "%1$s " + ANSI_WHITE + "    %2$s" + ANSI_RESET, l.getAndIncrement(), c))
                                .collect(Collectors.joining("," + System.lineSeparator(),
                                        System.lineSeparator(), ""))))
                        .collect(Collectors.joining("," + System.lineSeparator(), "", System.lineSeparator())));
                return TRUE;
            }
            return FALSE;
            }
        };
    }

    CommandHandler setTimeout() {
        return new CommandHandler(GROUP, "setTimeout", "timeout {number} {buildIndex}", "timeout 60 1",
                "Sets the maximum build timeout to 1 minute.") {
            @Override
            public boolean matches(String command) {
                return (command != null && command.matches("^timeout\\s([0-9]+)\\s([0-9]?)$")) || super.matches(command);
            }

            @Override
            public Boolean execute(String command) {
                return new SimpleCommand("^timeout\\s([0-9]+)\\s([0-9]?)$") {

                    public Boolean configure(Iterator<String> i) throws Exception {
                        if (!i.hasNext()) {
                            return FALSE;
                        }

                        i.next();

                        Duration timeout = Duration.ofSeconds(Integer.parseInt(i.next()));
                        if (i.hasNext()) {
                            NVV nvv;
                            Globals.config.timeoutMap.put(nvv = ctx.project().forProjectIndex(i.next()), timeout);
                            log.warn("timeout for {} is {} second", nvv, timeout);
                            return TRUE;
                        } else {
                            Globals.config.timeout = timeout;
                            log.warn("timeout is {} second", timeout);
                            return TRUE;
                        }
                    }
                }.apply(command);
            }
        };
    }
}