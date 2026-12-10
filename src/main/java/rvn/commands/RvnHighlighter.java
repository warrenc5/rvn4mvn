package rvn.commands;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.jline.reader.Highlighter;
import org.jline.reader.LineReader;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;

/**
 * Syntax highlighting for the rvn command line. Command handler groups are
 * highlighted white bold, names and verbs white, coordinate NVVs cyan,
 * numbers and number ranges green and paths magenta.
 *
 * @author wozza
 */
public class RvnHighlighter implements Highlighter {

    private static final AttributedStyle WHITE = AttributedStyle.DEFAULT.foreground(AttributedStyle.WHITE);
    private static final AttributedStyle GROUP = WHITE.bold();
    private static final AttributedStyle CYAN = AttributedStyle.DEFAULT.foreground(AttributedStyle.CYAN);
    private static final AttributedStyle GREEN = AttributedStyle.DEFAULT.foreground(AttributedStyle.GREEN);
    private static final AttributedStyle MAGENTA = AttributedStyle.DEFAULT.foreground(AttributedStyle.MAGENTA);

    /** tokens of digits, commas, ranges and ! ` directives e.g. 1`,3-5 */
    private static final Pattern NUMBERS = Pattern.compile("[0-9][0-9,\\-`!]*");
    private static final Pattern TOKENS = Pattern.compile("\\S+|\\s+");

    private final Set<String> handlerTokens = new HashSet<>();
    private final Set<String> groupTokens = new HashSet<>();

    public RvnHighlighter(List<CommandHandler> handlers) {
        for (CommandHandler handler : handlers) {
            add(groupTokens, handler.group);
            add(handlerTokens, handler.name);
            add(handlerTokens, handler.verb);
        }
    }

    private void add(Set<String> tokens, String token) {
        if (token != null && !token.isEmpty()) {
            tokens.add(token.toLowerCase());
        }
    }

    @Override
    public AttributedString highlight(LineReader reader, String buffer) {
        AttributedStringBuilder sb = new AttributedStringBuilder(buffer.length());
        if (buffer == null || buffer.isEmpty()) {
            return sb.toAttributedString();
        }
        var matcher = TOKENS.matcher(buffer);
        while (matcher.find()) {
            String token = matcher.group();
            sb.append(token, styleFor(token));
        }
        return sb.toAttributedString();
    }

    private AttributedStyle styleFor(String token) {
        if (groupTokens.contains(token.toLowerCase())) {
            return GROUP;
        }
        if (handlerTokens.contains(token.toLowerCase())) {
            return WHITE;
        }
        if (token.contains("/")) {
            return MAGENTA;
        }
        if (token.contains(":")) {
            return CYAN;
        }
        if (NUMBERS.matcher(token).matches()) {
            return GREEN;
        }
        return AttributedStyle.DEFAULT;
    }
}