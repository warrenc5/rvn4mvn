package rvn.config;
import rvn.project.Project;
import rvn.project.NVV;
import rvn.Rvn;
import rvn.Globals;

import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;
import static rvn.Globals.projects;

/**
 * Matches projects against maven coordinate patterns
 * (groupId:artifactId:version:classifier) and answers dependency questions
 * about the project graph. Extracted from {@link Project}.
 *
 * @author wozza
 */
public class NvvMatcher {

    private final Logger log = LoggerFactory.getLogger(this.getClass());
    private static final Logger slog = LoggerFactory.getLogger(Rvn.class);

    public boolean matchNVV(String project, String match) {
        if (project.equals("::")) {
            return true;
        }
        return project.matches(expandNVVRegex(match));
    }

    public boolean matchNVV(NVV project, String match) {
        return project.toString().matches(expandNVVRegex(match));
    }

    public boolean matchNVV(NVV nvv, Path path) {
        return matchNVV(nvv) && Rvn.getPathWatcher().matchFiles(path);
    }

    public boolean matchNVV(NVV nvv) {
        Config config = Rvn.getConfigFactory().getConfig(nvv);

        boolean matchIncludes = config.matchArtifactIncludes.isEmpty() || config.matchArtifactIncludes.stream().filter(s -> matchSafe(nvv, s)).findFirst().isPresent();

        boolean matchExcludes = config.matchArtifactExcludes.stream().filter(s -> match(nvv, s)).findFirst().isPresent();

        return matchIncludes && !matchExcludes;
    }

    public boolean matchSafe(NVV nvv, String s) {

        try {
            return match(nvv, s);
        } catch (PatternSyntaxException pse) {
            log.warn("{} {}", pse.getMessage(), s);
        }

        return false;
    }

    public boolean match(NVV nvv, String s) throws PatternSyntaxException {
        boolean matches = nvv.toString().matches(s = expandNVVMatch(s));

        if (matches) {
            log.debug("matches artifact {} {}", s, nvv);
        } else {
            log.trace("doesn't match artifact {} {}", s, nvv);
        }
        return matches;
    }

    public static boolean isNVV(String command) {
        return command.matches(".*:.*");
    }

    //return a project if the given project is in the dependency list of that project
    //or if that projects parent is the given project 
    public Stream<NVV> projectDepends(String nvv) {

        return projects.entrySet().stream()
                .flatMap(e -> e.getValue().stream())
                .filter(e -> matchNVV(e, nvv) || parentDepends(e, nvv))
                .map(e -> e);
    }

    public Stream<NVV> projectDepends(NVV nvv) {

        return projects.entrySet().stream()
                .filter(e -> e.getValue().contains(nvv) || parentDepends(e.getKey(), nvv))
                .map(e -> e.getKey());
    }

    public boolean projectDepends(NVV nvv, String dep) {
        return projects.get(nvv).stream().anyMatch(n -> match(n, dep));
    }

    public boolean parentDepends(NVV root, String nvv) {
        NVV parent = root.parent;

        if (root.parent != null && matchNVV(root.parent, nvv)) {
            return true;
        } else if (parent != null) {
            if (projectDepends(parent, nvv)) {
                return true;
            } else {
                return parentDepends(parent, nvv);
            }
        }
        return false;
    }

    public boolean parentDepends(NVV root, NVV nvv) {
        NVV parent = root.parent;

        if (root.parent != null && root.parent.equals(nvv)) {
            return true;
        } else if (parent != null) {
            if (parent.deps.contains(nvv)) {
                return true;
            } else {
                return parentDepends(parent, nvv);
            }
        }
        return false;
    }

    public static String expandNVVRegex(String match) {
        StringBuilder bob = new StringBuilder();

        if (match.length() == 0) {
            match = ":";
        }

        for (int i = 0; i < match.length(); i++) {
            Character c = match.charAt(i);
            bob.append(c);
            if (':' == c) {
                if (i == 0) {
                    bob.insert(i, ".*");

                } else if (i == match.length() - 1) {
                    bob.append(".*");
                } else {
                }
                if (match.length() > i + 1 && c.equals(match.charAt(i + 1))) {
                    bob.append(".*");
                }
            }
        }

        if (bob.toString().equals(match)) {
            bob = new StringBuilder(".*" + match + ".*");
        }

        slog.trace("matching {} {}", match, bob);
        return bob.toString();
    }

    public static String expandNVVMatch(String s) {

        StringBuilder bob = new StringBuilder();
        if (!s.startsWith("^")) {
            bob.append("^");
        }
        if (s.startsWith(":")) {
            bob.append("^.*");
        }
        bob.append(s);
        if (s.endsWith(":")) {
            bob.append(".*");
        }

        if (!s.endsWith("$")) {
            bob.append("$");
        }

        slog.trace("{}->{}", s, bob);
        return bob.toString();
    }
}