//JAVA_OPTIONS --enable-native-access=ALL-UNNAMED -Djava.util.logging.config.file=src/main/resources/logging.properties
//DEPS mobi.mofokom:graalson:1.0.8-SNAPSHOT
//DEPS mobi.mofokom:graalson-trax:1.0.5-SNAPSHOT
//DEPS org.jline:jline:3.30.17
//DEPS org.jline:jline-terminal-jansi:3.30.17
//DEPS org.jline:jline-terminal-jna:3.30.17
//DEPS org.slf4j:slf4j-jdk14:2.0.7
//DEPS org.slf4j:slf4j-api:2.0.7
//DEPS org.bouncycastle:bcprov-jdk18on:1.78.1
//DEPS org.bouncycastle:bcpkix-jdk18on:1.78.1
//DEPS org.apache.maven:maven-core:3.6.3
//DEPS org.apache.maven:maven-artifact:3.6.3
//DEPS org.apache.maven.resolver:maven-resolver-impl:1.0.3
//DEPS org.codehaus.plexus:plexus-classworlds:2.6.0
//DEPS org.jgrapht:jgrapht-core:1.5.3
//DEPS jakarta.xml.bind:jakarta.xml.bind-api:3.0.1
//DEPS jakarta.json:jakarta.json-api:2.1.0
//DEPS io.netty:netty-all:4.1.90.Final
//TODO
// create aggregate pom for known projects to resolve deps
package rvn;
import rvn.util.Hasher;
import rvn.util.CombinedPrintStream;
import rvn.project.ImportFinder;
import rvn.project.Project;
import rvn.repo.ProxyServer;
import rvn.watcher.PathWatcher;
import rvn.watcher.EventWatcher;
import rvn.config.ConfigFactory;
import rvn.config.Config;
import rvn.build.BuildIt;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileReader;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.URL;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Scanner;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadFactory;
import java.util.logging.LogManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import rvn.commands.CommandHttpServer;
import rvn.commands.CommandProcessor;

import java.util.stream.Stream;

import static rvn.util.Ansi.ANSI_BOLD;
import static rvn.util.Ansi.ANSI_GREEN;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.util.Ansi.ANSI_WHITE;
import static rvn.util.Util.log;
import static rvn.util.Util.logX;

/**
 *
 * @author wozza
 */
public class Rvn extends Thread implements Startable {

    /**
     * TODO: autoResume -rf module projects
     */
    private ImportFinder iFinder;
    private final List<Startable> startables = new CopyOnWriteArrayList<>();
    private Logger log = LoggerFactory.getLogger(Rvn.class);
    private static Logger slog = LoggerFactory.getLogger(Rvn.class);

    private Map<String, String> hashes;
    private Path config;
    static boolean ee = false;

    public static final String lockFileName = ".lock.rvn";

    private static PrintStream out = System.out;
    private static PrintStream err = System.err;

    private static Rvn rvn = null;
    private final BuildIt buildIt;
    private final Project project;

    static {
        rvn = Rvn.getInstance();
        Globals.init();
    }

    public synchronized static Rvn getInstance() {
        return rvn;
    }

    /**
     * tee stdout/stderr to /tmp/rvn.log with ansi escape codes stripped from
     * the file copy - the console keeps whatever colours it would show.
     */
    private static void teeToLog() {
        try {
            java.nio.file.Path log = java.nio.file.Paths.get("/tmp/rvn.log");
            java.nio.file.OpenOption[] opts = new java.nio.file.OpenOption[]{
                java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.APPEND,
                java.nio.file.StandardOpenOption.WRITE
            };
            System.setOut(new CombinedPrintStream(System.out, java.nio.file.Files.newOutputStream(log, opts), true));
            System.setErr(new CombinedPrintStream(System.err, java.nio.file.Files.newOutputStream(log, opts), true));
        } catch (Exception ex) {
            System.err.println("could not tee to /tmp/rvn.log " + ex.getMessage());
        }
    }

    public static void main(String[] args) throws Exception {
        teeToLog();
        LoggerFactory.getLogger("anonymous").warn(ANSI_BOLD + ANSI_GREEN + "Raven 4 Maven" + ANSI_RESET);
        Rvn rvn = new Rvn(args);
        rvn.init();
        //Globals.locations.addAll(Arrays.asList(args).stream().filter(s -> !s.startsWith("!")).collect(toList()));
        rvn.start();
        if (Globals.config == null || Globals.config.proxy) {
            Globals.ps = new ProxyServer(Globals.config == null ? 8443 : Globals.config.proxyPort);
            Globals.ps.start(); //FIXME: close thread
        }
        rvn.join();
        //Thread.sleep(5000);
        System.err.println(String.format("************** Exited ************************"));
    }

    private Duration timeout = Duration.ofSeconds(60);

    public static ThreadFactory tFactory = new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {

            Thread t;

            t = new Thread(r);
            t.setName(r.getClass().getSimpleName());

            t.setUncaughtExceptionHandler(new UncaughtExceptionHandler() {
                @Override
                public void uncaughtException(Thread t, Throwable e) {
                    slog.error("+++++++ {}", e.getMessage(), e);
                }
            });
            return t;
        }
    };
    private CommandProcessor commandProcessor;
    /** background filesystem scan started in init() */
    private Thread scannerThread;
    /** true when --scan-first was given: complete the scan before jline starts */
    private boolean scanFirst = false;

    public Rvn() throws Exception {

        this.setName("Rvn_Main");

        this.setDefaultUncaughtExceptionHandler((e, t) -> {
            log.warn("{} {}", e.getName(), t.getMessage(), t);
        });

        System.out.print(ANSI_RESET + ANSI_RESET + ANSI_WHITE);
        project = getProject();
        buildIt = getBuildIt();
        addStartable(buildIt);
        addStartable(getPathWatcher());
        addStartable(getEventWatcher());
        this.setDaemon(true);
    }

    public Rvn(String[] args) throws Exception {
        this();

        Arrays.stream(args)
                .flatMap(arg -> Stream.of(arg.split("\\s+")))
                .filter(arg -> {
                    if ("--scan-first".equals(arg)) {
                        scanFirst = true;
                        return false;
                    }
                    return true;
                })
                .map(Path::of)
                .distinct()
                .forEach(p -> {
                    Path normalized = p.toAbsolutePath().normalize();
                    if (getConfigFactory().isConfigFile(p)) {
                        Globals.configs.add(p);
                    } else {
                        getConfigFactory().scanForConfigs(p);
                        log.trace("adding {}", normalized);
                        Globals.locations.add(normalized.toString());
                        Globals.cliLocations.add(normalized.toString());
                    }
                });

    }

    @Override
    public void run() {
        if (scanFirst || shellStdIn()) {
            // --scan-first given, or stdin inherited from the shell
            // (e.g. a here-string <<< 1 or a pipe) - bring the watchers up
            // and wait for the scan to finish before setting up jline, so
            // the commands run against the discovered projects
            try {
                startAll();
            } catch (Exception ex) {
                logX(log, ex);
            }
            awaitScan();
            processStdIn();
        } else {
            // interactive console - the user interface comes up immediately
            // while the scan runs in the background
            processStdIn();
            try {
                startAll();
            } catch (Exception ex) {
                logX(log, ex);
            }
        }

        while (this.isAlive()) {
            try {
                Thread.currentThread().sleep(200l);
            } catch (InterruptedException ex) {
            }
        }
    }

    /**
     * true when stdin is inherited from the shell (e.g. a here-string,
     * pipe or file redirect). System.inheritedChannel() only reports this
     * in a native image - on the JVM it is always null, so fall back to
     * the missing console.
     */
    private static boolean shellStdIn() {
        try {
            if (System.inheritedChannel() != null) {
                return true;
            }
        } catch (IOException ex) {
            // ignore
        }
        return System.console() == null;
    }

    private void processStdIn() {
        try {
            commandProcessor.processStdIn();
        } catch (IOException ex) {
            log(log, ex);
        } catch (Exception ex) {
            logX(log, ex);
        }
    }

    /** wait for the background scan and path watcher registration to complete */
    private void awaitScan() {
        joinQuietly(scannerThread, "rvn-scanner");
        joinQuietly(getPathWatcher(), "rvn-pathwatcher");
    }

    private static void joinQuietly(Thread thread, String name) {
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                slog.warn("interrupted waiting for {}", name);
            }
        }
    }

    public void init() throws Exception {
        this.commandProcessor = new CommandProcessor(this);

        log.trace("{}", System.getProperties());

        getHasher().readHashes();
        Globals.loadFailMap();

        URL location = Rvn.class.getProtectionDomain().getCodeSource().getLocation();
        System.out.println("Code in  " + location.getFile());
        System.out.println("Running in " + Paths.get(".").toAbsolutePath().normalize().toString());
        getConfigFactory().loadDefaultConfiguration();
        getConfigFactory().addDefaultLocation();

        // http command listener - ephemeral port unless commandPort is configured
        Thread httpListener = tFactory.newThread(() -> {
            try {
                new CommandHttpServer(Globals.config == null ? 0 : Globals.config.commandPort, commandProcessor).start();
            } catch (Exception ex) {
                logX(log, ex);
            }
        });
        httpListener.setName("rvn-command-http");
        httpListener.setDaemon(true);
        httpListener.start();

        // scan the filesystem in the background so the user interface
        // comes up immediately while projects are discovered
        Thread scanner = tFactory.newThread(() -> {
            try {
                getConfigFactory().scan();
                project.updateIndex();
            } catch (Exception ex) {
                logX(log, ex);
            }
        });
        scanner.setName("rvn-scanner");
        scanner.setDaemon(true);
        scanner.start();
        scannerThread = scanner;
    }

    public Optional<String> getExtensionByStringHandling(String filename) {
        return Optional.ofNullable(filename).filter(f -> f.contains("."))
                .map(f -> f.substring(filename.lastIndexOf(".") + 1));
    }

    public static void resetOut() {
        System.setOut(out);
        System.setErr(err);
    }

    public static void writeFileToStdout(Path tp) throws FileNotFoundException, IOException {
        writeFileToStdout(tp.toFile());
    }

    public static void writeFileToStdout(File tf) throws FileNotFoundException, IOException {
        if (tf != null) {
            try (FileReader reader = new FileReader(tf)) {
                char c[] = new char[1024];
                while (reader.ready()) {
                    int l = reader.read(c);
                    slog.info(new String(c, 0, l));
                }
            }
            slog.info(ANSI_WHITE + "{}" + ANSI_RESET, tf);
        }
    }

    static {
        try {
            // prefer the configured file, fall back to the classpath resource
            String config = System.getProperty("java.util.logging.config.file");
            URL resource = null;
            if (config != null && !config.isBlank() && new File(config).exists()) {
                resource = new File(config).toURI().toURL();
            } else {
                resource = Rvn.class.getResource("/logging.properties");
            }
            if (resource != null) {
                LogManager.getLogManager().readConfiguration(resource.openStream());
                System.err.println("configured logging " + resource.toExternalForm());
            } else {
                System.err.println("no /logging.properties found in classpath");
            }
        } catch (IOException ex) {
        }
    }

    static void easterEgg() {
        slog.info(new Scanner(Rvn.class.getResourceAsStream("/rvn.txt")).useDelimiter("\r").next());
    }

    public static BuildIt getBuildIt() {
        return BuildIt.getInstance();
    }

    public static PathWatcher getPathWatcher() {
        return PathWatcher.getInstance();
    }

    public static Project getProject() {
        return Project.getInstance();
    }

    public static ConfigFactory getConfigFactory() {
        return ConfigFactory.getInstance();
    }

    public static EventWatcher getEventWatcher() {
        return EventWatcher.getInstance();
    }

    public static Hasher getHasher() {
        return Hasher.getInstance();
    }

    public static ImportFinder getImportFinder() {
        return ImportFinder.getInstance();
    }

    public static Config getGlobalConfig() {
        return Globals.config;
    }

    public CommandProcessor getCommandHandler() {
        return this.commandProcessor;
    }

    public static void exit(int i) {
        System.exit(1);
    }

    public Rvn addStartable(Startable startable) {
        startables.add(startable);
        return this;
    }

    public void startAll() throws Exception {
        for (Startable startable : startables) {
            startable.start();
        }
    }

    public void stopAll() {
        startables.forEach(Startable::stop);
    }

}
