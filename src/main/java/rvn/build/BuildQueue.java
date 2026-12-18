package rvn.build;
import rvn.config.Config;
import rvn.project.DependencyResolver;
import rvn.project.NVV;
import rvn.Rvn;
import rvn.Globals;

import java.time.Duration;
import java.util.Deque;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import static rvn.Globals.config;
import static rvn.Globals.futureMap;

/**
 * Owns the build queue, the executor that schedules builds and the
 * semaphore guarding the builder loop. Extracted from {@link BuildIt}.
 *
 * @author wozza
 */
class BuildQueue {

    private final Logger log = LoggerFactory.getLogger(this.getClass());

    private static BuildQueue instance;

    static {
        // class initialisation is synchronised by the JVM, giving safe
        // one-time creation without double-checked locking
        instance = new BuildQueue();
    }

    static BuildQueue getInstance() {
        return instance;
    }

    // the deque identity is stable: recomputes replace its contents in place,
    // never the field, so the builder thread's monitor on q stays valid even
    // when a project file edit re-schedules builds mid-build
    final Deque<NVV> q = new ConcurrentLinkedDeque<>();
    final ScheduledThreadPoolExecutor executor;
    final Semaphore lock = new Semaphore(1);

    private BuildQueue() {
        executor = new ScheduledThreadPoolExecutor(10, Rvn.tFactory);
    }

    void stopAllBuilds() {
        if (futureMap.isEmpty()) {
            log.warn("no future");
        } else {
            futureMap.keySet().forEach(nvv -> ProcessRunner.getInstance().stopBuild(nvv));
        }
        q.clear();
        DependencyResolver.getInstance().clear();
    }

    public synchronized void scheduleFuture(NVV nvv, boolean immediate) {
        Duration batchWait = immediate ? Duration.ZERO : Config.getConfig(nvv).batchWaitMap.getOrDefault(nvv, config.batchWait);
        log.debug("scheduleFuture {} immediate {} batchWait {}", nvv, immediate, batchWait);

        futureMap.computeIfPresent(nvv, (nvv1, future) -> {
            Boolean interrupt = config.interruptMap.getOrDefault(nvv1, config.interrupt);
            if (future.isDone()) {
                return null;
            } else if (interrupt) {
                if (future instanceof ScheduledFuture) {
                    log.debug("already scheduled {}", nvv1);
                    return null;
                } else {
                    synchronized (futureMap) {
                        ProcessRunner.getInstance().stopBuild(nvv);
                    }
                    return null;
                }
            } else {
                log.debug("already queued/running {}", nvv1);
                return future;
            }
        });

        futureMap.computeIfAbsent(nvv, nvv1 -> {
            log.debug("submitting {} with batchWait {} ms", nvv, batchWait.toMillis());
            ScheduledFuture<?> future = executor.schedule(() -> {
                log.debug("task executing {} with batchWait {} ms", nvv, batchWait.toMillis());
                try {
                    build(nvv);
                } catch (Throwable e) {
                    // catch Throwable, not Exception - an Error (e.g. stack
                    // overflow in the graph code) would otherwise vanish into
                    // the future
                    log.error("build task threw {}", e.toString(), e);
                } finally {
                    //futureMap.remove(nvv);
                }
                return null;
            }, batchWait.toMillis(), TimeUnit.MILLISECONDS);
            log.debug("waiting for future {} in {}", nvv, batchWait);
            return future;
        });
    }

    synchronized void build(NVV... nvvs) {
        log.debug("build {}", java.util.Arrays.toString(nvvs));
        for (NVV nvv : nvvs) {

            DependencyResolver.getInstance().buildDeps(nvv, true);
        }

        synchronized (q) {
            q.clear();
            q.addAll(DependencyResolver.getInstance().reduceG2Q());
        }
        log.debug("queue now {}", q);
    }
}