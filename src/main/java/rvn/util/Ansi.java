package rvn.util;

/**
 *
 * @author wozza
 */
public class Ansi {

    public static final boolean isAnsi() {

        String term = System.getenv().get("TERM");
        boolean isAnsi = System.console() != null && term != null && (term.contains("color") || term.contains("xterm"));
        return isAnsi;
    }

    /** set from the "color" config option - forces escape codes even when piped; true by default */
    private static volatile boolean force = true;
    public static volatile Boolean IS_ANSI = false;
    public static volatile String ANSI_RESET = "";
    public static volatile String ANSI_BOLD = "";
    public static volatile String ANSI_BLACK = "";
    public static volatile String ANSI_RED = "";
    public static volatile String ANSI_GREEN = "";
    public static volatile String ANSI_YELLOW = "";
    public static volatile String ANSI_BLUE = "";
    public static volatile String ANSI_PURPLE = "";
    public static volatile String ANSI_CYAN = "";
    public static volatile String ANSI_WHITE = "";
    public static volatile String ANSI_GREY = "";
    /** orange - distinguishes "never built" from errors in red */
    public static volatile String ANSI_ORANGE = "";
    public static volatile String ANSI_ITALIC = "";
    /** project coordinates - cyan */
    public static volatile String ANSI_PROJECT = "";
    /** file system path - purple */
    public static volatile String ANSI_PATH = "";

    static {
        refresh();
    }

    /**
     * Sets ansi escape codes on or off. True by default - "color": false in a
     * config file disables them.
     */
    public static synchronized void forceColor(boolean f) {
        force = f;
        refresh();
    }

    private static synchronized void refresh() {
        IS_ANSI = force || isAnsi();
        ANSI_RESET = IS_ANSI ? "\u001B[0m" : "";
        ANSI_BOLD = IS_ANSI ? "\u001B[1m" : "";
        ANSI_BLACK = IS_ANSI ? "\u001B[30m" : "";
        ANSI_RED = IS_ANSI ? "\u001B[31m" : "";
        ANSI_GREEN = IS_ANSI ? "\u001B[32m" : "";
        ANSI_YELLOW = IS_ANSI ? "\u001B[33m" : "";
        ANSI_BLUE = IS_ANSI ? "\u001B[34m" : "";
        ANSI_PURPLE = IS_ANSI ? "\u001B[35m" : "";
        ANSI_CYAN = IS_ANSI ? "\u001B[36m" : "";
        ANSI_WHITE = IS_ANSI ? "\u001B[37m" : "";
        ANSI_GREY = IS_ANSI ? "\u001B[38;5;244m" : "";
        ANSI_ORANGE = IS_ANSI ? "\u001B[38;5;208m" : "";
        ANSI_ITALIC = IS_ANSI ? "\u001B[3m" : "";
        ANSI_PROJECT = ANSI_CYAN;
        ANSI_PATH = ANSI_PURPLE;
    }

}