package rvn.project;

import java.nio.file.Path;
import rvn.Globals;
import rvn.Rvn;
import static rvn.util.Ansi.ANSI_GREEN;
import static rvn.util.Ansi.ANSI_ORANGE;
import static rvn.util.Ansi.ANSI_PATH;
import static rvn.util.Ansi.ANSI_PROJECT;
import static rvn.util.Ansi.ANSI_RED;
import static rvn.util.Ansi.ANSI_RESET;

/**
 * The build status of a project as far as rvn knows it, derived from the
 * persisted state: the fail map (last build failed) and the project hash
 * index (a successful build happened here at some point). Drives the
 * status mark shown next to the build index in project listings.
 *
 * @author wozza
 */
public enum BuildStatus {

    /** last build failed - red cross */
    FAILED(ANSI_RED + "\u2717" + ANSI_RESET, ANSI_RED),
    /** never built here, or status unknown - orange star */
    NEVER_BUILT(ANSI_ORANGE + "*" + ANSI_RESET, ANSI_ORANGE),
    /** built and up to date - green tick */
    BUILT(ANSI_GREEN + "\u2714" + ANSI_RESET, ANSI_GREEN);

    private final String mark;
    /** colour of the build index number, matching the status mark */
    private final String indexColor;

    BuildStatus(String mark, String indexColor) {
        this.mark = mark;
        this.indexColor = indexColor;
    }

    /** the ansi coloured status mark for listings */
    public String mark() {
        return mark;
    }

    public static BuildStatus of(NVV nvv) {
        // a failed build also leaves no successful hash, so check first
        if (Globals.failMap.containsKey(nvv)) {
            return FAILED;
        }
        if (!Rvn.getHasher().hasProjectHash(nvv)) {
            return NEVER_BUILT;
        }
        return BUILT;
    }

    /**
     * The central project listing line: status mark, build index number
     * coloured to match the status, cyan coordinates and purple pom path.
     * Used wherever a project list is displayed.
     */
    public static String listLine(NVV nvv, Path pom) {
        final BuildStatus status = of(nvv);
        return status.mark()
                + " " + status.indexColor + Globals.buildIndex.indexOf(nvv) + ANSI_RESET
                + " " + ANSI_PROJECT + nvv + ANSI_RESET
                + (pom != null ? " " + ANSI_PATH + pom + ANSI_RESET : "");
    }
}
