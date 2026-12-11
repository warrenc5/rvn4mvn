package rvn.commands;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.stream.StreamSupport;
import org.jline.reader.EndOfFileException;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.ParsedLine;
import org.jline.reader.Parser;
import org.jline.reader.SyntaxError;
import org.jline.reader.UserInterruptException;
import org.jline.reader.impl.history.DefaultHistory;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import rvn.Rvn;
import rvn.util.CloseableIterator;

import static rvn.Globals.thenFinished;
import static rvn.Globals.thenStarted;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.util.Ansi.ANSI_YELLOW;
import static rvn.util.Util.prettyDuration;

/**
 *
 * @author wozza
 */
public class CommandProcessor {

    private Logger log = LoggerFactory.getLogger(Rvn.class);

    public List<CommandHandler> commandHandlers;
    private final List<CommandGroup> commandGroups;

    public CommandProcessor(final Rvn rvn) {
        commandHandlers = new ArrayList<>();
        Commands commands = new Commands();
        commandHandlers.addAll(commands.createCommandHandlers(rvn, this));
        commandGroups = commands.groups();
        thenFinished = Instant.now();
        thenStarted = Instant.now();
    }

    public void processStdIn() throws IOException {
        final Terminal terminal = TerminalBuilder.builder()
                //.system(true)
                //.color(true)
                //.streams(System.in, System.out)
                .jna(true)
                .build();
        final Path historyFile = Paths.get(System.getProperty("user.home"), ".rvn.history");
        final DefaultHistory history = new DefaultHistory();
        loadHistory(history, historyFile);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> saveHistory(history, historyFile)));

        final LineReader lineReader
                = LineReaderBuilder.builder()
                        .terminal(terminal)
                        .history(history)
                        .option(LineReader.Option.MENU_COMPLETE, true)
                        .completer(new CommandCompleter(commandHandlers, commandGroups))
                        .highlighter(new RvnHighlighter(commandHandlers))
                        //.parser(new MyParser())
                        .build();

        CloseableIterator<String> iterator = new CloseableIterator<String>() {
            String line;

            public boolean hasNext() {
                return (line = lineReader.readLine()) != null;
            }

            public String next() {
                log.info(line);
                return line;
            }

            @Override
            public void close() throws IOException {
                saveHistory(history, historyFile);
                terminal.close();
            }
        };

        this.processStdIn(iterator);
    }

    /** load the command history from ~/.rvn.history */
    private void loadHistory(DefaultHistory history, Path historyFile) {
        try {
            if (Files.exists(historyFile)) {
                Files.readAllLines(historyFile).stream()
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .forEach(history::add);
            }
        } catch (IOException ex) {
            log.debug("reading history {} {}", historyFile, ex.getMessage());
        }
    }

    /** persist the command history to ~/.rvn.history */
    private void saveHistory(DefaultHistory history, Path historyFile) {
        try {
            if (historyFile.getParent() != null) {
                Files.createDirectories(historyFile.getParent());
            }
            Files.write(historyFile, StreamSupport.stream(history.spliterator(), false)
                    .map(org.jline.reader.History.Entry::line)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toList()));
        } catch (IOException ex) {
            log.warn("saving history {} {}", historyFile, ex.getMessage());
        }
    }

    private void processStdIn(Iterator<String> iterator) throws IOException {
        new StdInProcessor(iterator).start();
    }

    public void processCommand(final String command2) {
        final String command = command2.trim();
        log.info(ANSI_YELLOW + "{}" + ANSI_RESET + " last build finished " + ANSI_YELLOW + "{}" + ANSI_RESET + " ago. last build started " + ANSI_YELLOW + "{}" + ANSI_RESET + " ago.",
                LocalTime.now(), prettyDuration(Duration.between(thenFinished, Instant.now())), prettyDuration(Duration.between(thenStarted, Instant.now())));

        // an exact "name args" invocation wins over loose regex matchers
        // (e.g. "listProjects .*:jdocbook" is not a coordinate command)
        Optional<Boolean> handled = commandHandlers.stream()
                .filter(c -> c.matchesNameForm(command))
                .map(c -> c.apply(command))
                .filter(b -> Boolean.TRUE.equals(b))
                .findFirst()
                .or(() -> commandHandlers.stream().map(
                        c -> c.apply(command)
                )
                        .filter(b -> Boolean.TRUE.equals(b)).findFirst());
        if (handled.isPresent()) {
            if (handled.get().booleanValue()) {
                log.info("{}", (char) (new Random().nextInt(5) + 1));
            }
        }
    }

    private static class MyParser implements Parser {

        public MyParser() {
        }

        @Override
        public ParsedLine parse(String string, int i, ParseContext pc) throws SyntaxError {
            throw new UnsupportedOperationException("Not supported yet." + string);
        }
    }

    class StdInProcessor extends Thread {

        private Spliterator<String> splt;
        private final Iterator<String> iterator;
        private int count;

        private StdInProcessor(Iterator<String> iterator) {
            splt = Spliterators.spliterator(iterator, Long.MAX_VALUE,
                    Spliterator.ORDERED | Spliterator.NONNULL);
            this.iterator = iterator;
            this.setName(this.getClass().getSimpleName());
        }

        public void run() {
            log.info("commanded ? for help");

            while (this.isAlive()) {
                Thread.yield();
                try {
                    StreamSupport.stream(splt, false).onClose(() -> {
                        try {
                            ((Closeable) iterator).close();
                        } catch (IOException ex) {
                            log.error(null, ex);
                        }
                    })
                            .forEach(CommandProcessor.this::processCommand);
                    this.count =0 ;
                } catch (UserInterruptException x) {
                    log.info("got break in cmd handler");
                    if (++count > 2) {
                        log.info("okay kill me");
                        System.exit(1);
                    }
                } catch (EndOfFileException x) {
                    // stdin closed - save the history, close the terminal and shut down
                    log.info("end of input - shutting down");
                    try {
                        ((Closeable) iterator).close();
                    } catch (IOException ex) {
                        log.debug("closing terminal - {}", ex.getMessage());
                    }
                    System.exit(0);
                } catch (Exception x) {
                    log.info("{} in cmd handler", x.getMessage());
                    log.warn("{}", x.getMessage(), x);
                } catch (Error x) {
                    log.info("{} in cmd handler", x.getMessage());
                    log.warn("{}", x.getMessage(), x);
                    log.error("see ya l8r");
                    System.exit(1);
                }
            }

            log.info("commandless");

        }
    }
}
