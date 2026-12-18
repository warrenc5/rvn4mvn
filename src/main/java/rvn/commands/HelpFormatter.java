package rvn.commands;

import static rvn.util.Ansi.ANSI_BOLD;
import static rvn.util.Ansi.ANSI_ITALIC;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.util.Ansi.ANSI_WHITE;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Renders the aligned help table of registered commands, sorted by group
 * then name. Where a command's verb is the same as its example the example
 * column is left blank rather than repeating the value. When filters are
 * given only rows whose group or name prefix-matches one of them (ignoring
 * case) are shown; returns null when nothing matches.
 */
public class HelpFormatter {

    public static String table(List<CommandHandler> handlers) {
        return table(handlers, List.of());
    }

    public static String table(List<CommandHandler> handlers, List<String> filters) {
        String[] header = {"Group", "Name", "Verb", "Example", "Description"};
        List<String[]> rows = new ArrayList<>();
        for (CommandHandler c : handlers) {
            rows.add(new String[]{
                c.group, c.name, c.verb,
                c.verb.equals(c.format) ? "" : c.format,
                c.description});
        }

        rows.sort(Comparator.comparing((String[] row) -> nullSafe(row[0]), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(row -> nullSafe(row[1]), String.CASE_INSENSITIVE_ORDER));

        if (!filters.isEmpty()) {
            rows.removeIf(row -> filters.stream().noneMatch(f ->
                (row[0] != null && row[0].toLowerCase().startsWith(f))
                || (row[1] != null && row[1].toLowerCase().startsWith(f))));
            if (rows.isEmpty()) {
                return null;
            }
        }

        int[] widths = new int[header.length - 1];
        for (int i = 0; i < widths.length; i++) {
            widths[i] = header[i].length();
        }
        for (String[] row : rows) {
            for (int i = 0; i < widths.length; i++) {
                widths[i] = Math.max(widths[i], row[i] == null ? 0 : row[i].length());
            }
        }

        StringBuilder out = new StringBuilder();
        out.append(formatRow(header, widths)).append('\n');
        for (String[] row : rows) {
            out.append(formatRow(row, widths)).append('\n');
        }
        return out.toString();
    }

    private static String nullSafe(String s) {
        return s == null ? "" : s;
    }

    private static String formatRow(String[] row, int[] widths) {
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < widths.length; i++) {
            String cell = String.format("%-" + widths[i] + "s", row[i] == null ? "" : row[i]);
            if (i == 1) {
                // style the name column after padding so the escape codes
                // do not affect the column widths
                cell = ANSI_BOLD + ANSI_WHITE + cell + ANSI_RESET;
            }
            line.append(cell);
            line.append("  ");
        }
        String description = row[row.length - 1];
        line.append(description == null ? "" : ANSI_ITALIC + description + ANSI_RESET);
        return line.toString();
    }
}