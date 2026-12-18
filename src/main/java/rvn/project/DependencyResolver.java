package rvn.project;
import rvn.build.Graph;
import rvn.Rvn;
import rvn.Globals;
import rvn.util.Ansi;

import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import static java.util.stream.Collectors.toList;
import static rvn.util.Ansi.ANSI_PROJECT;
import static rvn.util.Ansi.ANSI_CYAN;
import static rvn.util.Ansi.ANSI_GREEN;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.Globals.buildArtifact;
import static rvn.Globals.buildIndex;
import static rvn.Globals.buildPaths;
import static rvn.Globals.parent;
import static rvn.Globals.projects;
import static rvn.Globals.toBuild;

/**
 * Builds and reduces the dependency graph of projects that need building.
 * Extracted from {@link BuildIt} - owns the {@link Graph} and the
 * to-build ordering.
 *
 * @author wozza
 */
public class DependencyResolver {

    private final Logger log = LoggerFactory.getLogger(this.getClass());

    private static DependencyResolver instance;

    static {
        // class initialisation is synchronised by the JVM, giving safe
        // one-time creation without double-checked locking
        instance = new DependencyResolver();
    }

    public static DependencyResolver getInstance() {
        return instance;
    }

    private Graph g;
    private final Set<NVV> inProgress = new HashSet<>();

    private void initGraph() {
        g = new Graph();
    }

    public void calculateToBuild() {

        buildPaths.entrySet().stream().forEach(e -> {
            NVV nvv = e.getValue();
            if (Rvn.getProject().needsBuild(nvv) && Rvn.getHasher().projectHashChanged(nvv)) {
                if (!toBuild.contains(nvv)) {
                    toBuild.add(nvv);
                }
            } else {
                // the persisted project hash says it is up to date -
                // needsBuild alone is unreliable across restarts because
                // the session scoped per-file hashes start empty
                toBuild.remove(nvv);
            }
        });

        Collections.sort(toBuild, new Comparator<NVV>() {
            @Override
            public int compare(NVV o1, NVV o2) {
                return Long.compare(buildIndex.indexOf(o1), buildIndex.indexOf(o2));
            }
        });
        // no listing here - the found lines in Project.processPom already
        // show each project with its build index; ~ lists them on demand
    }

    public void clear() {
        if (g != null) {
            g.clear();
        }
    }

    public void removeVertex(NVV nvv) {
        if (g != null) {
            g.removeVertex(nvv);
        }
    }

    public synchronized void buildDeps(NVV nvv, boolean root) {
        // guard against recursion cycles (nvv -> parent -> children incl. nvv)
        // keyed on in-flight state, not graph membership: Graph.insert implicitly
        // adds vertices, so containsVertex would suppress every recursive call
        if (inProgress.contains(nvv)) {
            log.debug("already processing {}", nvv);
            return;
        }
        inProgress.add(nvv);
        try {
            buildDepsInner(nvv, root);
        } finally {
            inProgress.remove(nvv);
        }
    }

    private void buildDepsInner(NVV nvv, boolean root) {
        log.debug("requested to build {}", nvv);
        if (g == null) {
            initGraph();
        }
        synchronized (g) {
            try {
                g.addVertex(nvv);
                if (nvv.parent != null) { //add all parents
                    Optional<NVV> pNvv = Rvn.getProject().getProject(nvv.parent);
                    if (pNvv.isPresent() && pNvv.get().isParent && !g.containsVertex(pNvv.get())) { //&& Rvn.getProject().needsBuild(pNvv.get())) {
                        log.debug("add parent {} before {}", pNvv.get(), nvv);
                        g.insert(pNvv.get(), nvv);
                        buildDeps(pNvv.get(), false);
                    };
                }

                if (nvv.isParent) { //add all children
                    parent.entrySet().stream()
                            .filter((t) -> nvv.equals(t.getValue()))
                            .map(t -> t.getKey())
                            .forEach(n -> {
                                buildDeps(n, true);
                                // parent before each child; the child's own
                                // parent branch skips when the parent vertex
                                // already exists, so insert the edge here
                                g.insert(nvv, n);
                            });
                }

                //Build all projects upon which you depend before you
                List<NVV> dependencies = getBuildableDependencies(nvv);
                log.debug("dependencies of {}: {}", nvv, dependencies);
                dependencies.stream()
                        .forEach(n -> {
                            g.insert(n, nvv);
                            log.debug("add dep {} before {}", n, nvv);
                            buildDeps(n, false);
                        });

                //Build all projects which depend on you after you
                List<NVV> dependants = getBuildableDependants(nvv);
                log.debug("dependants of {}: {}", nvv, dependants);
                dependants.stream()
                        .filter(n -> !n.equals(nvv))
                        .forEach(n -> {
                            g.insert(nvv, n);
                            log.debug("add {} after {}", n, nvv);
                            buildDeps(n, false);
                        });

            } catch (RuntimeException x) {
                log.warn("{} {}", nvv, x.getMessage(), x);

            }
        }
    }

    public synchronized List<NVV> getBuildableDependencies(NVV nvv) {
        List<NVV> collect = nvv.deps
                .stream()
                .map(nvv2 -> Rvn.getProject().resolveGAV(nvv2))
                .flatMap(nvv3 -> Globals.buildIndex.stream().filter(n -> n.equals(nvv3)))
                .collect(toList());
        return collect;
    }

    public synchronized List<NVV> getBuildableDependants(NVV nvv) {
        List<NVV> collect = projects.entrySet().stream()
                .flatMap(e -> Rvn.getProject().projectDepends(nvv))
                .collect(toList());

        List<NVV> collect1 = collect.stream().filter(nvv3 -> Globals.buildArtifact.containsKey(nvv3))
                .collect(toList());
        return collect1;

    }

    public Deque<NVV> reduceG2Q() {
        if (g == null) {
            initGraph();
        }
        return g.reduceG2Q();
    }
}