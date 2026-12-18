package rvn.build;
import rvn.project.NVV;
import rvn.util.Ansi;
import rvn.config.Config;
import rvn.Rvn;
import rvn.Globals;
import static rvn.util.Util.prettyDuration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.codehaus.plexus.classworlds.launcher.Launcher;

import static rvn.Globals.agProjects;
import static rvn.Globals.buildIndex;
import static rvn.Globals.config;
import static rvn.Globals.failMap;
import static rvn.Globals.processMap;
import static rvn.Globals.toBuild;
import static rvn.util.Ansi.ANSI_BOLD;
import static rvn.util.Ansi.ANSI_CYAN;
import static rvn.util.Ansi.ANSI_GREEN;
import static rvn.util.Ansi.ANSI_PURPLE;
import static rvn.util.Ansi.ANSI_RED;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.util.Ansi.ANSI_WHITE;
import static rvn.util.Ansi.ANSI_YELLOW;

/**
 * A single build command execution: spawns the process (or runs in-process
 * via the maven Launcher for the daemon), waits for the timeout and
 * archives the output. Extracted from the anonymous {@link Supplier} that
 * used to live in {@link ProcessRunner#doBuild}.
 *
 * @author wozza
 */
record BuildTask(NVV nvv, Config config, String commandFinal, List<String> filtered, Path projectPath, String mvnOpts, String javaHome, boolean daemon, int commandIndex, CompletableFuture<Boolean> result, ProcessRunner runner) implements Supplier<Boolean> {

    private static final Logger log = LoggerFactory.getLogger(ProcessRunner.class);

    @Override
    public Boolean get() {
        int exit = 0;
        Callable<Path> archive = null;
        Instant then = Instant.now();
        Process p = null;
        boolean timedOut = false;
        boolean failed = false;
        Path lockFile = projectPath.getParent().resolve(Rvn.lockFileName);
        var timeout = config.timeoutMap.getOrDefault(nvv, config.timeout);
        final String[] filteredArgs = filtered.toArray(new String[filtered.size()]);

        try {
            lockFile = Files.createFile(lockFile);
            Globals.lockFiles.add(lockFile);
        } catch (IOException ex) {
            log.error("{}", ex.getMessage());
        }
        try {
            Globals.thenStarted = Instant.now();
            if (daemon) {
                log.info("running in process " + ANSI_WHITE + " {}" + ANSI_YELLOW + " {}" + ANSI_RESET, filtered, prettyDuration(timeout));
                applyMavenHome(config.mavenHomeMap.getOrDefault(nvv, config.mavenHome));
                archive = runner.redirectOutput(nvv, commandIndex, null);
                exit = Launcher.mainWithExitCode(filteredArgs);
            } else {
                log.info("spawning new process " + ANSI_BOLD + ANSI_WHITE + " {}" + ANSI_RESET + ANSI_YELLOW + " {}" + ANSI_RESET, filtered, prettyDuration(timeout));
                ProcessBuilder pb = new ProcessBuilder().directory(projectPath.getParent().toFile()).command(filteredArgs);
                archive = runner.redirectOutput(nvv, commandIndex, pb);
                configureEnvironment(pb);
                p = pb.start();
                Globals.processMap.put(projectPath, p);
                //lock.unlock();
                if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                    timedOut = true;
                    runner.stopBuild(nvv);
                }
            }
        } catch (InterruptedException ex) {
            runner.stopProcess(p);
            throw new RuntimeException("build failed " + ex.getMessage(), ex);
        } catch (Exception ex) {
            failed = true;
            log.error("build failed {}", ex.getMessage(), ex);
            throw new RuntimeException("build failed " + ex.getMessage(), ex);
            //result.completeExceptionally(ex);
        } finally {
            // an exception in the try block leaves exit at 0 - don't report PASSED
            if (failed) {
                exit = 1;
            }
            Path output = runner.archiveOutput(nvv, archive);
            try {
                boolean deleted = Files.deleteIfExists(lockFile);
                Globals.lockFiles.remove(lockFile);
                log.info("lock file deleted {}", deleted);
            } catch (IOException ex) {
                log.error(null, ex);
            }
            if (daemon) {
                Rvn.resetOut();
            } else {
                processMap.remove(projectPath);
                exit = p.exitValue();
            }
            logSummary(exit, timedOut, output, then);
            if (exit != 0) {
                // the output was already streamed live when showOutput is on
                boolean showOutput = config.showOutputMap.getOrDefault(nvv, config.showOutput);
                if (output != null && !showOutput) {
                    try {
                        Rvn.writeFileToStdout(output);
                    } catch (IOException ex) {
                        log.error(null, ex);
                    }
                }
                throw new RuntimeException("exit code " + exit); //Boolean.FALSE);
            } else {
                result.complete(Boolean.TRUE);
                toBuild.remove(nvv);
                if (failMap.remove(nvv) != null) {
                    Globals.saveFailMap();
                }
            }
            Globals.thenFinished = Instant.now();
        }
        throw new RuntimeException("not performed");
    }

    /**
     * The in-process maven Launcher needs its classworlds configuration -
     * the mvn script supplies it via -Dclassworlds.conf=${MAVEN_HOME}/bin/
     * m2.conf. Set the same system properties from the mavenHome config,
     * falling back to the M2_HOME environment variable.
     */
    private static void applyMavenHome(String mavenHome) {
        if (mavenHome == null || mavenHome.isBlank()) {
            mavenHome = System.getenv("M2_HOME");
        }
        if (mavenHome == null || mavenHome.isBlank()) {
            return;
        }
        String home = mavenHome.trim();
        if (home.startsWith("~")) {
            home = Globals.userHome + home.substring(1);
        }
        Path conf = Paths.get(home, "bin", "m2.conf");
        if (!Files.exists(conf)) {
            log.warn("mavenHome has no {} - falling back to maven on the PATH", conf);
            return;
        }
        System.setProperty("maven.home", home);
        System.setProperty("classworlds.conf", conf.toString());
        log.debug("maven.home {} classworlds.conf {}", home, conf);
    }

    /**
     * Env overrides, MAVEN_OPTS and JAVA_HOME handling for the spawned
     * process.
     */
    private void configureEnvironment(ProcessBuilder pb) {
        pb.environment().putAll(System.getenv());

        if (!config.env.isEmpty()) {
            log.info("env overrides {}", config.env);
            pb.environment().putAll(config.env);
            log.trace("env {}", pb.environment());
        }

        if (mvnOpts != null && !mvnOpts.trim().isEmpty()) {
            pb.environment().put("MAVEN_OPTS", mvnOpts);
        } else {
            pb.environment().put("MAVEN_OPTS", runner.removeDebug(pb.environment().getOrDefault("MAVEN_OPTS", "")));
        }
        if (log.isTraceEnabled()) {
            log.trace("{}", pb.environment().entrySet().stream().map((e) -> e.toString()).collect(Collectors.joining("\r\n", ",", "\r\n")));
        }
        if (javaHome != null && !javaHome.trim().isEmpty()) {
            if (Files.exists(Paths.get(javaHome))) {
                pb.environment().put("JAVA_HOME", javaHome);
                String path = "Path";
                pb.environment().put(path, new StringBuilder(javaHome).append(File.separatorChar).append("bin").append(File.pathSeparatorChar).append(pb.environment().getOrDefault(path, "")).toString()); //FIXME:  maybe microsoft specific
                if (log.isDebugEnabled()) {
                    log.debug("{}", pb.environment().entrySet().stream().filter((e) -> e.getKey().equals(path)).map((e) -> e.toString()).collect(Collectors.joining(",", ",", ",")));
                }
            } else {
                log.warn("JAVA_HOME {} does not exist, defaulting", javaHome);
            }
        }
    }

    /**
     * The PASSED/FAILED/TIMEDOUT summary line for a finished build.
     */
    private void logSummary(int exit, boolean timedOut, Path output, Instant then) {
        log.info((exit == 0 ? ANSI_GREEN : ANSI_RED) + "{} " + ANSI_CYAN + "{} " + ANSI_RESET + ((exit == 0) ? ANSI_GREEN : ANSI_RED) + (timedOut ? "TIMEDOUT" : (exit == 0 ? "PASSED" : "FAILED")) + " ({})" + ANSI_RESET + " with command " + ANSI_BOLD + ANSI_WHITE + "{}" + ANSI_RESET + ANSI_YELLOW + " {}" + ANSI_RESET + (exit == 0 ? ANSI_GREEN : ANSI_RED) + "\n{} " + ANSI_PURPLE + "\n{} {} {}" + ANSI_RESET, buildIndex.indexOf(nvv), nvv, exit, commandFinal, prettyDuration(Duration.between(then, Instant.now())), output != null ? output : "", buildIndex.indexOf(nvv), nvv.path, (nvv.parent != null ? nvv.parent.path : ""));
    }
}