package rvn.build;
import rvn.project.DependencyResolver;
import rvn.project.NVV;
import rvn.config.Config;
import rvn.Startable;
import rvn.Rvn;
import rvn.Globals;
import rvn.util.Ansi;

import java.nio.file.Path;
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
        // explicit build request - bypass the pre-build hash check
        Globals.forceBuilds.add(nvv);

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
        // explicit build request - bypass the pre-build hash check
        Arrays.stream(nvvs).forEach(Globals.forceBuilds::add);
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
            // sleep only when there is nothing queued - checking the
            // semaphore's wait queue is always empty (this thread is the
            // only consumer) which stalled every build by 2s
            synchronized (queue.q) {
                if (queue.q.isEmpty()) {
                    try {
                        Thread.currentThread().sleep(200l);
                    } catch (InterruptedException ex) {
                    }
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
                    boolean success = false;
                    try {
                        nvv = queue.q.peek();
                        log.info("building q {}", nvv);
                        //Thread.dumpStack();
                        success = doBuildTimeout(nvv);
                    } catch (Throwable t) {
                        log.error("{}", t.getMessage(), t);
                    } finally {

                        if (nvv != null) {
                            // the queue may have been recomputed while this
                            // build ran (a project file edit re-schedules);
                            // remove the built entry by value rather than
                            // blindly popping the head, which could drop a
                            // different, still unbuilt entry
                            queue.q.remove(nvv);
                            DependencyResolver.getInstance().removeVertex(nvv);
                            log.info("new result {}", queue.q);
                            if (!success) {
                                // a failed build invalidates its dependants -
                                // abort the rest of the queue rather than
                                // attempting builds that cannot succeed
                                log.warn(ANSI_RED + "build of {} failed - aborting build queue, {} entries dropped" + ANSI_RESET, nvv, queue.q.size());
                                queue.q.clear();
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
        // check the hash before actually building - skip queued builds whose
        // watched files are unchanged since the last successful build; explicit
        // (immediate or manual) builds are marked forced and bypass this
        if (!Globals.forceBuilds.remove(nvv) && !Rvn.getHasher().projectHashChanged(nvv)) {
            // the project is up to date - no longer pending a build
            toBuild.remove(nvv);
            log.info(ANSI_GREEN + "\u2714" + ANSI_RESET + " {} " + ANSI_CYAN + "{}" + ANSI_RESET, buildIndex.indexOf(nvv), nvv);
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
            // record the build so unchanged queue entries are skipped next time
            Rvn.getHasher().markProjectBuilt(nvv);
            // reload the NVV path in case the pom changed during the build
            try {
                Rvn.getProject().processPath(dir, false);
            } catch (Exception ex) {
                log.warn("reload {} {}", dir, ex.getMessage());
            }
        }
        return result;
    }

    private boolean doBuildTimeout(NVV nvv) {
        return doBuildTimeout(nvv, BuildIt.this::locateCommand);
    }

    boolean doBuildTimeout(NVV nvv, BiFunction<NVV, Path, List<String>> commandLocator) {
        java.util.concurrent.Future future = null;
        boolean success = false;
        try {
            //lock.unlock();
            future = doBuild(nvv, commandLocator);
            if (future == null) {
                throw new RuntimeException("no result, add some buildCommands to .rvn.json config file");
            }
            future.get(Globals.config.timeoutMap.getOrDefault(nvv, Globals.config.timeout).toMillis(), TimeUnit.MILLISECONDS); // {
            success = true;
            log.trace("builder next {}", nvv);
            Thread.yield();
        } catch (java.util.concurrent.CancellationException x) {
            // cancellation is a deliberate stop - leave the queue in place
            success = true;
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
        return success;
    }

    public String removeDebug(String s) {
        return ProcessRunner.getInstance().removeDebug(s);
    }
}