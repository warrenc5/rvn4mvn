package rvn.commands;

import static rvn.util.Ansi.ANSI_BOLD;
import static rvn.util.Ansi.ANSI_GREY;
import static rvn.util.Ansi.ANSI_ITALIC;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.util.Ansi.ANSI_WHITE;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jline.reader.Candidate;
import org.jline.reader.Completer;
import org.jline.reader.LineReader;
import org.jline.reader.ParsedLine;

/**
 * JLine tab completion backed by the registered {@link CommandHandler}s and
 * {@link CommandGroup}s. Completion is staged by what has been typed so far
 * (pline.line()):
 * <ul>
 * <li>nothing typed - each group (with its own description) followed by its
 * handlers' names</li>
 * <li>a group prefix typed, or a group token completed - the names for the
 * matching group(s)</li>
 * <li>a name prefix typed - the matching names</li>
 * <li>group+name, name or verb typed - the command arguments
 * (coordinates, build index numbers, watched paths)</li>
 * </ul>
 * Groups are supplied by the command container classes, not the individual
 * handlers. Group and name candidates are displayed with their metadata in
 * grey italics. JLine's menu sorts candidates by the {@code Candidate.sort}
 * field then value, so each group gets a sort bucket: the group row 2i and
 * its names 2i+1 (groups list order), arguments last.
 *
 * @author wozza
 */
public class CommandCompleter implements Completer {

    /** sort bucket for argument candidates - after all groups and names */
    private static final int ARGUMENTS_SORT = 1000;

    private final List<CommandHandler> handlers;
    private final List<CommandGroup> groups;
    /** group name (lower case) to its sort bucket base */
    private final Map<String, Integer> groupSort = new HashMap<>();

    public CommandCompleter(List<CommandHandler> handlers, List<CommandGroup> groups) {
        this.handlers = handlers;
        this.groups = groups;
        for (int i = 0; i < groups.size(); i++) {
            CommandGroup group = groups.get(i);
            if (group != null && group.name() != null) {
                groupSort.put(group.name().toLowerCase(), 2 * i);
            }
        }
    }

    @Override
    public void complete(LineReader reader, ParsedLine pline, List<Candidate> candidates) {
        String word = pline.word() == null ? "" : pline.word();
        String line = pline.line() == null ? "" : pline.line();
        Set<String> seen = new LinkedHashSet<>();

        // tokens fully typed before the word being completed
        String[] words = line.trim().isEmpty() ? new String[0] : line.trim().split("\\s+");
        int prior = word.isEmpty() ? words.length : Math.max(0, words.length - 1);

        if (prior == 0 && word.isEmpty()) {
            // stage 1: nothing typed - for each group supply the group
            // candidate followed by its handlers' names
            for (CommandGroup group : groups) {
                addGroup(candidates, seen, group);
                for (CommandHandler handler : handlers) {
                    if (startsWith(handler.group, group.name())) {
                        add(candidates, seen, handler, handler.name, word);
                    }
                }
            }
            return;
        }

        // stage 2: a group prefix is being typed - for each matching group
        // supply the group token followed by its handlers' names
        if (prior == 0 && !word.isEmpty() && anyGroupStartsWith(word)) {
            for (CommandGroup group : groups) {
                if (startsWith(group.name(), word)) {
                    addGroup(candidates, seen, group);
                    for (CommandHandler handler : handlers) {
                        if (startsWith(handler.group, group.name())) {
                            add(candidates, seen, handler, handler.name, "");
                        }
                    }
                }
            }
            return;
        }

        // stage 2c: a name prefix is being typed - supply the matching names
        if (!word.isEmpty()) {
            for (CommandHandler handler : handlers) {
                add(candidates, seen, handler, handler.name, word);
            }
        }

        // stage 2b: a group token has been completed (e.g. "build ") - supply
        // the names for that group, not arguments
        if (word.isEmpty() && prior > 0 && anyGroupStartsWith(words[prior - 1])) {
            String groupToken = words[prior - 1];
            for (CommandHandler handler : handlers) {
                if (startsWith(handler.group, groupToken)) {
                    add(candidates, seen, handler, handler.name, "");
                }
            }
            return;
        }

        // stage 3: command identity established (group+name, name or verb) -
        // supply the arguments for the matching handlers. When the word being
        // completed is empty (trailing space) the line so far establishes the
        // identity, otherwise the word itself does.
        String gate = word.isEmpty() ? line.trim() : word;
        for (CommandHandler handler : handlers) {
            if (!contextual(handler, gate)) {
                continue;
            }
            for (String value : handler.completions(word)) {
                if (seen.add(value)) {
                    candidates.add(new Candidate(value, display(handler, value), null, null, null, null, false, ARGUMENTS_SORT));
                }
            }
        }
    }

    /** true when any handler group starts with the typed word */
    private boolean anyGroupStartsWith(String word) {
        for (CommandHandler handler : handlers) {
            if (startsWith(handler.group, word)) {
                return true;
            }
        }
        return false;
    }

    /** add a group candidate once, displaying the group description */
    private void addGroup(List<Candidate> candidates, Set<String> seen, CommandGroup group) {
        if (group == null || group.name() == null || group.name().isEmpty()) {
            return;
        }
        if (seen.add(group.name())) {
            String value = ANSI_BOLD + ANSI_WHITE + group.name() + ANSI_RESET;
            int sort = groupSort.getOrDefault(group.name().toLowerCase(), 0);
            candidates.add(new Candidate(group.name(), greyItalic(value, group.description()), null, null, null, null, false, sort));
        }
    }

    /** add an identity token candidate when it matches the typed word prefix */
    private void add(List<Candidate> candidates, Set<String> seen, CommandHandler handler, String token, String word) {
        if (token == null || token.isEmpty()) {
            return;
        }
        if (!word.isEmpty() && !token.toLowerCase().startsWith(word.toLowerCase())) {
            return;
        }
        if (seen.add(token)) {
            int sort = groupSort.getOrDefault(handler.group == null ? "" : handler.group.toLowerCase(), ARGUMENTS_SORT) + 1;
            candidates.add(new Candidate(token, display(handler, token), null, null, null, null, false, sort));
        }
    }

    /**
     * A handler is contextual when the gate matches its command grammar
     * (verb/regex or group-name form) or is a prefix of its name. A bare
     * group match does not establish identity - arguments are only supplied
     * once the group and name, the name or the verb has been typed.
     */
    private static boolean contextual(CommandHandler handler, String gate) {
        return handler.matches(gate) || startsWith(handler.name, gate);
    }

    /** true when the token starts with the typed word - the word is a prefix being typed */
    private static boolean startsWith(String token, String word) {
        return token != null && !token.isEmpty() && token.toLowerCase().startsWith(word.toLowerCase());
    }

    /** grey italics metadata for a candidate */
    private static String greyItalic(String value, String metadata) {
        return value + ANSI_GREY + ANSI_ITALIC + " " + metadata + ANSI_RESET;
    }

    /** grey italics verb, format and description when completing a name */
    private static String display(CommandHandler handler, String value) {
        if (value.equals(handler.name)) {
            return greyItalic(value, handler.verb + " " + handler.format + " " + handler.description);
        }
        return value;
    }
}