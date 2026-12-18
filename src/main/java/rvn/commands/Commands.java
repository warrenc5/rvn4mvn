package rvn.commands;
import rvn.util.Hasher;
import rvn.project.Project;

import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import rvn.build.BuildIt;
import rvn.config.ConfigFactory;
import rvn.watcher.EventWatcher;
import rvn.watcher.PathWatcher;
import rvn.Rvn;
import static java.lang.Boolean.FALSE;
import static java.lang.Boolean.TRUE;

/**
 * Wires the command handlers in dispatch order. {@link CommandProcessor}
 * uses the first handler that matches, so the registration order below is
 * significant - keep it in sync with the command grammar. The handler
 * implementations live in the group classes:
 * <ul>
 * <li>{@link BuildCommands} - build control (stop, drain, rebuild, quit, numbers)</li>
 * <li>{@link OutputCommands} - output viewing (hide/show, fail map, logs)</li>
 * <li>{@link ProjectCommands} - coordinate/project selection (GAV, path, groups)</li>
 * <li>{@link ConfigCommands} - configuration (reload, show, timeouts)</li>
 * <li>{@link ClientCommands} - remote command client (post args to an http command server)</li>
 * </ul>
 *
 * @author wozza
 */
public class Commands {

    static final String HELP_GROUP = "helps";
    static final String HELP_GROUP_DESCRIPTION = "Help - print command help.";

    //private Logger log = Logger.getLogger(Commands.class.getName());
    private static final Logger log = LoggerFactory.getLogger(Commands.class);
    private final List<CommandGroup> groups = new ArrayList<>();
    private final Project project;
    private final EventWatcher eventWatcher;
    private final ConfigFactory configFactory;
    private final Hasher hasher;
    private final BuildIt buildIt;
    private PathWatcher pathWatcher;

    public Commands() {
        this.eventWatcher = Rvn.getEventWatcher();
        this.project = Rvn.getProject();
        this.hasher = Rvn.getHasher();
        this.configFactory = Rvn.getConfigFactory();
        this.buildIt = Rvn.getBuildIt();
        pathWatcher = Rvn.getPathWatcher();
    }

    /** the completion groups, one entry per command container */
    public List<CommandGroup> groups() {
        return groups;
    }

    public List<CommandHandler> createCommandHandlers(final Rvn rvn, CommandProcessor processor) {

        CommandContext ctx = new CommandContext(rvn, project, buildIt, hasher, eventWatcher, pathWatcher);
        BuildCommands build = new BuildCommands(ctx);
        OutputCommands output = new OutputCommands(ctx);
        ProjectCommands projects = new ProjectCommands(ctx);
        ConfigCommands config = new ConfigCommands(ctx);
        ClientCommands clients = new ClientCommands(ctx);

        groups.add(build.group());
        groups.add(output.group());
        groups.add(projects.group());
        groups.add(config.group());
        groups.add(clients.group());
        groups.add(new CommandGroup(HELP_GROUP, HELP_GROUP_DESCRIPTION));

        List<CommandHandler> commandHandlers = new ArrayList<>();

        commandHandlers.add(new CommandHandler(HELP_GROUP, "help", "?", "?", "Prints the help.") {
            @Override
            public Boolean execute(String command) {
                if (command.equals("?")) {
                    log.info("\n{}", HelpFormatter.table(processor.commandHandlers));
                    return TRUE;
                }
                return FALSE;
            }
        });

        // filtered help - help [group] [name]
        commandHandlers.add(new CommandHandler(HELP_GROUP, "help", "help", "help [group] [name]", "Prints the help, optionally filtered by group and/or name.") {
            @Override
            public boolean matches(String command) {
                return command != null && (command.trim().toLowerCase().startsWith(group) || super.matches(command));
            }

            @Override
            public Boolean execute(String command) {
                String[] args = command == null ? new String[0] : command.trim().split("\\s+");
                if (args.length == 0 || !"help".equalsIgnoreCase(args[0])) {
                    return FALSE;
                }
                List<String> filters = new ArrayList<>();
                for (int i = 1; i < args.length; i++) {
                    filters.add(args[i].toLowerCase());
                }
                String table = HelpFormatter.table(processor.commandHandlers, filters);
                if (table == null) {
                    log.info("no commands match {}", filters);
                } else {
                    log.info("\n{}", table);
                }
                return TRUE;
            }
        });

        // dispatch order matters - first matching handler wins
        commandHandlers.add(build.stopCurrentBuild()); // !
        commandHandlers.add(output.hideOutput()); // - {buildIndex}
        commandHandlers.add(output.showOutput()); // + {buildIndex}
        commandHandlers.add(output.showLastOutput()); // _
        commandHandlers.add(output.showLastFailed()); // |
        commandHandlers.add(build.repeatLastChange()); // .
        commandHandlers.add(build.drainQueue()); // !!
        commandHandlers.add(output.showFailMap()); // >
        commandHandlers.add(output.showFailEntry()); // >[0-9]
        commandHandlers.add(config.reload()); // @
        commandHandlers.add(config.showConfig()); // @@
        commandHandlers.add(build.listToBuild()); // backslash
        commandHandlers.add(build.buildAllToBuild()); // double backslash
        commandHandlers.add(build.clearHashes()); // ##
        commandHandlers.add(build.buildOutdated()); // #
        commandHandlers.add(config.listCommands()); // =
        commandHandlers.add(clients.client()); // client [host=] [port=] [path=]
        commandHandlers.add(projects.missingDeps()); // %
        commandHandlers.add(projects.searchDependents()); // &
        // before buildCoordinates - its isNVV matcher would swallow "<GAV"
        commandHandlers.add(projects.showParent()); // <
        // before buildCoordinates - its isNVV matcher would swallow "mvn g:a:v goal"
        commandHandlers.add(projects.runCommand()); // mvn|mvnd
        commandHandlers.add(projects.buildCoordinates()); // [GAV]
        commandHandlers.add(build.buildByPath()); // path
        commandHandlers.add(projects.dumpFile()); // path (*.out)
        commandHandlers.add(output.dumpFirstFail()); // >>
        commandHandlers.add(config.setTimeout()); // timeout
        commandHandlers.add(build.rebuildFailed()); // backtick
        commandHandlers.add(build.quit()); // q
        commandHandlers.add(build.proceedAll()); // [enter]
        commandHandlers.add(projects.listGroups()); // ~~
        commandHandlers.add(projects.listProjects()); // ~
        commandHandlers.add(build.numberRange()); // 10-20
        commandHandlers.add(build.buildNumbers()); // 100 101 102

        return commandHandlers;
    }
}