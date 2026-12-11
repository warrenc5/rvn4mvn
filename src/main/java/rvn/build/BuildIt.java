package rvn.build;
import rvn.project.DependencyResolver;
import rvn.project.NVV;
import rvn.config.Config;
import rvn.Startable;
import rvn.Rvn;
import rvn.Globals;
import rvn.util.Ansi;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import static rvn.util.Ansi.ANSI_CYAN;
import static rvn.util.Ansi.ANSI_GREEN;
import static rvn.util.Ansi.ANSI_RED;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.Globals.buildArtifact;
import static rvn.Globals.buildIndex;
import static rvn.Globals.futureMap;
import static rvn.Globals.lastChangeFile;
import static rvn.Globals.lastCommand;
import static rvn.Globals.processMap;
import static rvn.Globals.toBuild;

/**
 * Facade over the build machinery, kept as the public entry point and the
 * builder thread. The heavy lifting lives in:
 * <ul>
 * <li>{@link BuildQueue} - queue, executor and build scheduling</li>
 * <li>{@link ProcessRunner} - process management and output handling</li>
 * <li>{@link DependencyResolver} - build dependency graph</li>
 * <li>{@link CommandLocator} - locating commands for a project</li>
 * </ul>
 *
 * @author wozza
 */
public class BuildIt extends Thread implements Startable {

    private Logger log = LoggerFactory.getLogger(this.getClass());
    private static Logger slog = LoggerFactory.getLogger(Rvn.class);
    private static BuildIt instance;

    static {
        // class initialisation is synchronised by the JVM, giving safe
        // one-time creation without double-checked locking
        instance = new BuildIt();
    }

    public static BuildIt getInstance() {
        return instance;
    }

    // test hook for injecting mocks
    public static void setInstance(BuildIt instance) {
        BuildIt.instance = instance;
    }

    public ScheduledThreadPoolExecutor executor;
    public Semaphore lock;

    public BuildIt() {
        this.setName("BuildIt");
        BuildQueue queue = BuildQueue.getInstance();
        this.executor = queue.executor;
        this.lock = queue.lock;
        // touch the process runner so maven daemon detection runs once
        ProcessRunner.getInstance();

        this.setDefaultUncaughtExceptionHandler((e, t) -> {
            log.warn("{} {}", e.getName(), t.getMessage(), t);
        });
    }

    public void calculateToBuild() {
        DependencyResolver.getInstance().calculateToBuild();
    }

    public void buildACommand(Integer i, String command) {

        if (buildIndex.size() > i) {
            this.buildACommand(buildIndex.get(i), command);
        }
    }

    public void buildACommand(NVV nvv, String command) {
        lastChangeFile = null;

        if (command.equals("-")) {
            command = lastCommand.get(nvv);
            if (command == null) {
                List<String> located = locateCommand(nvv, null);
                if (located.isEmpty()) {
                    log.warn("no commands for {} - add buildCommands to the config", nvv);
                    return;
                }
                command = located.iterator().next();
            }
        } else {
            lastCommand.put(nvv, command);
        }

        if (command.startsWith("!")) {
            command = command.substring(1);
        }

        String cmd = command;

        executor.submit(() -> {
            doBuildTimeout(nvv, (nvv2, path) -> Arrays.asList(cmd));
        });
    }

    void buildAllCommands(NVV nvv) {
    }

    void buildAllCommands(Integer i) {

        lastChangeFile = null;

        /*if (buildIndex.size() > i) {
            Rvn.getEventWatcher().processChangeImmediatley(buildIndex.get(i));
        }*/
    }

    void buildACommand(NVV nvv, Integer i) {
        var config = Config.of(nvv);
        var commands = config.commands.get(nvv.toString());
        String cmd = commands.get(i);
        if (cmd.startsWith(Globals.INVERSE)) {
            cmd = cmd.substring(1);
        }
        buildACommand(nvv, cmd);
    }

    public List<String> locateCommand(NVV nvv, Path path) {
        return CommandLocator.getInstance().locateCommand(nvv, path);
    }

    public void stopAllBuilds() {
        BuildQueue.getInstance().stopAllBuilds();
    }

    public synchronized void scheduleFuture(NVV nvv, boolean immediate) {
        BuildQueue.getInstance().scheduleFuture(nvv, immediate);
    }

    public synchronized void build(NVV... nvvs) {
        BuildQueue.getInstance().build(nvvs);
    }

    public synchronized void buildDeps(NVV nvv, boolean root) {
        DependencyResolver.getInstance().buildDeps(nvv, root);
    }

    public synchronized List<NVV> getBuildableDependencies(NVV nvv) {
        return DependencyResolver.getInstance().getBuildableDependencies(nvv);
    }

    public synchronized List<NVV> getBuildableDependants(NVV nvv) {
        return DependencyResolver.getInstance().getBuildableDependants(nvv);
    }

    public void run() {
        log.info("waiting for builds");
        BuildQueue queue = BuildQueue.getInstance();
        while (this.isAlive()) {
            Thread.currentThread().yield();
            if (queue.lock.getQueueLength() == 0) {
                try {
                    Thread.currentThread().sleep(2000l);
                } catch (InterruptedException ex) {
                }
            }
            try {
                queue.lock.acquire();
            } catch (InterruptedException ex) {
                continue;
            }

            synchronized (queue.q) {
                if (!queue.q.isEmpty()) {
                    NVV nvv = null;
                    try {
                        nvv = queue.q.peek();
                        log.info("building q {}", nvv);
                        //Thread.dumpStack();
                        doBuildTimeout(nvv);
                    } catch (Throwable t) {
                        log.error("{}", t.getMessage(), t);
                    } finally {

                        if (nvv != null) {
                            try {
                                queue.q.pop();
                                DependencyResolver.getInstance().removeVertex(nvv);
                                log.info("new result {}", queue.q);
                            } catch (java.util.NoSuchElementException xNSE) {
                                log.warn("q gone");
                            }
                        }
                    }
                }
            }

            queue.lock.release();
        }

        log.info("builder exited - no more builds - restart");
        Thread.dumpStack();
    }

    public CompletableFuture<Boolean> doBuild(NVV nvv, BiFunction<NVV, Path, List<String>> commandLocator) {
        CompletableFuture<Boolean> result = null;
        Path dir = buildArtifact.get(nvv);
        if (dir == null) {
            log.info("no pom " + ANSI_CYAN + "{}" + ANSI_RESET, nvv);
            (result = new CompletableFuture<>()).complete(Boolean.FALSE);
            return result;
        }
        //lock.lock();
        if (processMap.containsKey(dir)) {
            log.warn("already building " + ANSI_CYAN + "{}" + ANSI_RESET, nvv);
            (result = new CompletableFuture<>()).complete(Boolean.FALSE);
            return result;
        }
        List<String> commandList = commandLocator.apply(nvv, dir);
        log.debug("{} all commands {}", nvv, commandList);
        for (String command : commandList) {
            if (command.startsWith("!")) {
                continue;
            } else if ("exit".equals(command)) { //FIXME move this to commands
                System.exit(0);
            }
            boolean block = true;
            if (command.startsWith("-")) {
                block = false;
                command = command.substring(1);
            }
            CompletableFuture<Boolean> future = ProcessRunner.getInstance().doBuild(nvv, command, dir);
            if (result == null) {
                result = future;
                futureMap.put(nvv, result);
            }
            if (block) {
                result.join();
            } else {
                result.thenCombineAsync(future, (b, v) -> b && v);
            }
            result.exceptionally((x) -> { //FIXME user handleAsync from doBuild
                log.warn("clearing graph because {}", x.getMessage());
                DependencyResolver.getInstance().clear();
                return true;
            });
        }
        if (result != null) { //WTF? this is the chained result 
            result.whenComplete((r, t) -> { //FIXME user handleAsync from doBuild
                if (r == true && t != null) {
                    //buildDeps(nvv, true);
                }
            });

            result.exceptionally((x) -> { //FIXME user handleAsync from doBuild
                log.warn("clearing graph because 2 {}", x.getMessage());
                DependencyResolver.getInstance().clear();
                return true;
            });
        }
        if (result == null) {
            log.info("no commands to build");
        }
        if (result != null && result.getNow(Boolean.FALSE)) {
            dir.toFile().setLastModified(Instant.now().toEpochMilli());
        }
        return result;
    }

    private void doBuildTimeout(NVV nvv) {
        doBuildTimeout(nvv, BuildIt.this::locateCommand);
    }

    void doBuildTimeout(NVV nvv, BiFunction<NVV, Path, List<String>> commandLocator) {
        java.util.concurrent.Future future = null;
        try {
            //lock.unlock();
            future = doBuild(nvv, commandLocator);
            if (future == null) {
                throw new RuntimeException("no result, add some buildCommands to .rvn.json config file");
            }
            future.get(Globals.config.timeoutMap.getOrDefault(nvv, Globals.config.timeout).toMillis(), TimeUnit.MILLISECONDS); // {
            log.trace("builder next {}", nvv);
            Thread.yield();
        } catch (java.util.concurrent.CancellationException x) {
            log.warn(ANSI_GREEN + " {} " + ANSI_RED + "Cancelled" + ANSI_RESET + " {}", buildIndex.indexOf(nvv), nvv);
        } catch (java.util.concurrent.CompletionException ex) {
            if (ex.getCause() instanceof InterruptedException) {
                log.warn(ANSI_GREEN + " {} " + ANSI_RED + "ERROR" + ANSI_RESET + " build {} interrupted", buildIndex.indexOf(nvv), nvv);
            } else if (ex.getCause() instanceof java.util.concurrent.TimeoutException) {
                log.warn(ANSI_GREEN + " {} " + ANSI_RED + "ERROR" + ANSI_RESET + " build {} timedout", buildIndex.indexOf(nvv), nvv);
            } else {
                log.warn(ANSI_GREEN + " {} " + ANSI_RED + "ERROR" + ANSI_RESET + " build {} completed with {} {} {}", buildIndex.indexOf(nvv), nvv, ex.getClass().getSimpleName(), ex.getMessage(), Arrays.asList(ex.getStackTrace()).subList(0, ex.getStackTrace().length));
                log.error("{}", ex.getMessage());
                //log.log(Level.SEVERE, ex.getMessage(), ex);
            }
        } catch (java.util.concurrent.TimeoutException | RuntimeException | InterruptedException | java.util.concurrent.ExecutionException ex) {
            log.warn(ANSI_GREEN + " {} " + ANSI_RED + "ERROR" + ANSI_RESET + " waiting for build {} because {} {} {}", buildIndex.indexOf(nvv), nvv, ex.getClass().getSimpleName(), ex.getMessage(), Arrays.asList(ex.getStackTrace()).subList(0, ex.getStackTrace().length));
            log.error("{}", ex.getMessage(), ex);
        } finally {
            Rvn.resetOut();
        }
    }

    public String removeDebug(String s) {
        return ProcessRunner.getInstance().removeDebug(s);
    }
}