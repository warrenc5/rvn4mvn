package rvn.build;
import rvn.project.NVV;
import rvn.config.Config;
import rvn.Rvn;
import rvn.Globals;
import rvn.repo.SettingsMirrors;
import rvn.util.Ansi;
import rvn.util.CombinedPrintStream;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.stream.Collectors;
import static rvn.util.Ansi.ANSI_BOLD;
import static rvn.util.Ansi.ANSI_CYAN;
import static rvn.util.Ansi.ANSI_PURPLE;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.util.Ansi.ANSI_WHITE;
import static rvn.util.Ansi.ANSI_YELLOW;
import static rvn.Globals.agProjects;
import static rvn.Globals.buildArtifact;
import static rvn.Globals.buildIndex;
import static rvn.Globals.config;
import static rvn.Globals.failMap;
import static rvn.Globals.futureMap;
import static rvn.Globals.logs;
import static rvn.Globals.processMap;
import static rvn.Globals.toBuild;

/**
 * Runs build commands as processes (or in-process via the maven Launcher
 * when the daemon is in use) and manages their output. Extracted from
 * {@link BuildIt} - owns process lifecycle, output redirection and
 * archiving.
 *
 * @author wozza
 */
class ProcessRunner {

    private final Logger log = LoggerFactory.getLogger(this.getClass());

    private static ProcessRunner instance;

    static {
        // class initialisation is synchronised by the JVM, giving safe
        // one-time creation without double-checked locking
        instance = new ProcessRunner();
    }

    static ProcessRunner getInstance() {
        return instance;
    }

    private final ScheduledThreadPoolExecutor executor;

    private ProcessRunner() {
        this.executor = BuildQueue.getInstance().executor;
        detectMavenDaemon();
    }

    private boolean haveMvnD;

    private Map<NVV, List<String>> commandIndex = new HashMap<>();

    /**
     * The result of expanding and assembling a build command: the final
     * command string, its split/filtered argument list and whether it
     * should run in the maven daemon.
     */
    private record AssembledCommand(String commandFinal, List<String> filtered, boolean daemon) {}

    private int calculateCommandIndex(NVV nvv, String command, Path dir) {
        List<String> list = commandIndex.computeIfAbsent(nvv, (nvv1) -> new ArrayList<>());
        if (!list.contains(command)) {
            list.add(command);
        }
        return list.indexOf(command);
    }

    CompletableFuture<Boolean> doBuild(NVV nvv, String command, Path projectPath) {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        Config config = Config.getConfig(nvv);
        String mvnOpts = config.mvnOptsMap.getOrDefault(nvv, Globals.config.mvnOpts);
        String javaHome = config.javaHomeMap.getOrDefault(nvv, Globals.config.javaHome);
        String mvn = "mvn ";
        int commandIndex = calculateCommandIndex(nvv, command, projectPath);
        if (command.indexOf(mvn) >= 0 && command.indexOf("-f") == -1) {
            command = new StringBuilder(command).insert(command.indexOf(mvn) + mvn.length(), " -f %1$s ").toString();
        }

        String cmd = String.format(command, ANSI_PURPLE + projectPath + ANSI_WHITE) + ANSI_RESET;
        if (command.isEmpty()) {
            log.info("already running " + ANSI_CYAN + "{} " + ANSI_WHITE + "{}" + ANSI_RESET, nvv, command);
            result.completeExceptionally(new Exception(String.format("already running " + ANSI_CYAN + "%1$s " + ANSI_WHITE + "%2$s" + ANSI_RESET, nvv, command)));
            return result;
        } else {
            log.debug("building " + ANSI_CYAN + "{} -> " + ANSI_WHITE + "{}" + ANSI_RESET, nvv, cmd);
        }
        AssembledCommand assembled = assembleCommand(nvv, command, projectPath, config);
        BuildTask task = new BuildTask(nvv, config, assembled.commandFinal(), assembled.filtered(), projectPath, mvnOpts, javaHome, assembled.daemon(), commandIndex, result, this);
        return result.completeAsync(task, executor); //FIXME use handle with handler
    }

    /**
     * Expands the user command into the final command string, split
     * argument list and daemon flag: appends mvn args, swaps the mvn
     * invocation for the configured command (or mvnd), formats the
     * project path and inserts any settings file.
     */
    private AssembledCommand assembleCommand(NVV nvv, String command, Path projectPath, Config config) {
        String mvn = "mvn ";
        String mvnCmd = config.mvnCmdMap.getOrDefault(nvv, Globals.config.mvnCmd);
        boolean directMvn = false;
        if (command.contains(mvn)) {
            directMvn = true;
            command = command + " " + config.mvnArgsMap.getOrDefault(nvv, config.mvnArgs) + " ";
        }

        boolean daemon = config.daemonMap.getOrDefault(nvv, config.daemon) && command.contains(mvn);
        if (directMvn) {
            if (agProjects.contains(nvv)) {
                command = new StringBuilder(command).insert(command.indexOf(mvn) + mvn.length(), " -N ").toString();
            }

            if (daemon) {
                if (haveMvnD) {
                    //command = command.replace("mvn ", "-Drvn.mvn");
                    command = command.replace("mvn ", "mvnd "); //FIXME: for windows
                }
            } else {
                command = command.replace("mvn ", mvnCmd + " ");
            }
        }
        final String commandFinal = String.format(command, projectPath);
        String[] args = commandFinal.split(" ");
        final List<String> filtered = Arrays.stream(args).filter((s) -> s.trim().length() > 0).collect(Collectors.toList());
        String settings = config.settingsMap.getOrDefault(nvv, Globals.config.settings);

        if (settings == null) {
            Path settingsPath = projectPath.getParent().resolve("settings.xml");
            if (Files.exists(settingsPath)) {
                log.info("auto detected settings {}", settingsPath);
                settings = "settings.xml";
            }
        }

        if (settings != null) {
            log.info("{}", settings);
            Path settingsPath = projectPath.getParent().resolve(Paths.get(settings));
            if (Files.exists(settingsPath)) {
                // project settings.xml mirrors feed the proxy redirect state
                SettingsMirrors.ingest(settingsPath.toAbsolutePath());
                if (command.startsWith(mvn)) {
                    filtered.add(1, "-s");
                    filtered.add(2, settingsPath.toAbsolutePath().toString());
                }
            } else {
                log.warn("settings {} does not exist", settings);
            }
        }
        if (nvv.isParent) {
            filtered.add("-N");
        }
        return new AssembledCommand(commandFinal, filtered, daemon);
    }

    void stopBuild(NVV nvv) {
        log.info("stopping {}", nvv);

        if (processMap.containsKey(nvv)) {
            log.info("stopping process {}", nvv);
            try {
                stopProcess(processMap.get(nvv));

            } catch (Exception x) {
                log.error("{}", x.getMessage(), x);
            } finally {
                processMap.remove(nvv);
            }
        }

        if (futureMap.containsKey(nvv)) {
            log.info("cancelling future {}", nvv);
            try {
                java.util.concurrent.Future future = futureMap.get(nvv);
                if (future == null) {
                    log.info("future gone{}", nvv);
                } else {
                    future.cancel(true);
                }
            } catch (CancellationException x) {
                log.info("cancelled future {}", nvv);
                //log.log(Level.SEVERE, x.getMessage(), x);
            } catch (RuntimeException x) {
                log.info("rtx - cancelled future {}", x.getMessage(), x);
            } finally {
                log.info("removed {}", nvv);
                futureMap.remove(nvv);
            }
        }

        Rvn.resetOut();
        log.info("stopped {}", nvv);
    }

    void stopProcess(Process p) {
        //FIXME: java9
        boolean java9 = true;
        if (p == null) {
            log.error("process was null");
            return;
        }

        p.destroy();
        if (java9) {
            p.descendants().forEach(ph -> ph.destroy());
        }

        p.destroyForcibly();
        if (java9) {
            p.descendants().forEach(ph -> ph.destroyForcibly());
        }
        log.info("destroyed {}", p.info());
    }

    Callable<Path> redirectOutput(NVV nvv, int commandIndex, ProcessBuilder pb) throws IOException {
        boolean showOutput = Globals.config.showOutputMap.getOrDefault(nvv, Globals.config.showOutput);
        File tf = File.createTempFile("rvn-", formalizeFileName("-" + nvv.toString()) + ".out");
        File nf;
        if (Globals.config.reuseOutputMap.getOrDefault(nvv, Globals.config.reuseOutput)) {
            nf = new File(tf.getParentFile(), formalizeFileName("rvn-" + nvv.toString() + "-" + commandIndex) + ".out");
            if (!tf.renameTo(nf)) {
                if (!nf.exists()) {
                    log.warn("rename file failed {}", nf.getAbsolutePath());
                }
            }
        } else {
            nf = tf;
        }
        AtomicBoolean done = new AtomicBoolean();
        if (pb == null) {
            // in-process maven writes via System.out/err - tee console and file
            FileOutputStream fos = new FileOutputStream(nf);
            if (showOutput) {
                System.setOut(new CombinedPrintStream(System.out, fos));
                System.setErr(new CombinedPrintStream(System.err, fos));
            } else {
                System.setOut(new PrintStream(fos));
                System.setErr(new PrintStream(fos));
            }
        } else {
            pb.redirectOutput(nf);
            pb.redirectError(nf);
            if (showOutput) {
                tailOutput(nf, done);
            }
        }
        log.info("redirecting to " + ANSI_WHITE + "{}" + ANSI_RESET, nf);
        Path tp = Path.of(tf.toURI());
        Path np = Path.of(nf.toURI());
        return () -> {
            done.set(true);
            logs.add(tp);
            if (Files.exists(np) && Files.exists(tp) && !Files.isSameFile(tp, np)) {
                Files.copy(np, tp, StandardCopyOption.REPLACE_EXISTING);
            }
            failMap.put(nvv, tp);
            Globals.saveFailMap();
            return tp;
        };
    }

    /**
     * Streams a redirected output file to the console while a build runs -
     * polls for newly appended bytes, does a final drain once {@code done}
     * is set and exits.
     */
    private void tailOutput(File f, AtomicBoolean done) {
        Thread t = new Thread(() -> {
            long pos = 0;
            try {
                while (!done.get() || f.length() > pos) {
                    long size = f.length();
                    if (size > pos) {
                        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
                            raf.seek(pos);
                            byte[] buf = new byte[(int) (size - pos)];
                            raf.readFully(buf);
                            System.out.write(buf);
                            System.out.flush();
                            pos = size;
                        }
                    }
                    Thread.sleep(200);
                }
            } catch (Exception ex) {
                // file removed or interrupted - stop tailing
            }
        }, "rvn-tail-output");
        t.setDaemon(true);
        t.start();
    }

    Path archiveOutput(NVV nvv, Callable<Path> archive) {
        if (archive != null) {
            try {
                Path call = archive.call();
                log.trace("finally {} {}", nvv, call);
                return call;
            } catch (Exception ex) {
                log.error("{}", ex.getMessage(), ex);
            }
        }
        return null;
    }

    private String formalizeFileName(String string) {
        return sanitizeOutName(string.replace(':', '-').replace('.', '_'));
    }

    private String sanitizeOutName(String nvvName) {
        return nvvName.replaceAll("[\\{\\}\\.\\$]", "");
    }

    String removeDebug(String s) {
        String s2 = s.replaceFirst("-Xrunjdwp:[0-9A-Za-z_,=]+", "");
        return s2;
    }

    private void detectMavenDaemon() {
        try {
            new ProcessBuilder("mvnd", "--status")
            .start()
            .onExit()
            .handle((p, t) -> {
                if (p.exitValue() == 0) {
                    log.info(ANSI_BOLD + ANSI_YELLOW + "maven daemon mvnd detected, using" + ANSI_RESET);
                    haveMvnD = true;
                    return true;

                }
                return false;
            });
        } catch (IOException ex) {
            log.error(ex.getMessage(), ex);
        }

    }
}
