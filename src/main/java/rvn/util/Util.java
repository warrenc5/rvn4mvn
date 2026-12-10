package rvn.util;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import rvn.Rvn;

import rvn.util.NodeListIterator;

/**
 *
 * @author wozza
 */
public class Util {

    private static final Logger slog = LoggerFactory.getLogger(Rvn.class);

    public static void logX(Logger log, Exception ex) {
        log.error(ex.getMessage(), ex);
    }

    public static void log(Logger log, Exception ex) {
        log.error(ex.getMessage());
    }

    public static String prettyDuration(Duration d) {
        if (d.toHours() > 24) {
            return d.toDays() + " days";
        }
        StringBuilder sb = new StringBuilder();
        long hours = d.toHours();
        long minutes = d.toMinutesPart();
        if (hours > 0) {
            sb.append(hours).append("h ");
        }
        if (hours > 0 || minutes > 0) {
            sb.append(minutes).append("m ");
        }
        // seconds to at most 2 decimal places
        double seconds = Math.round((d.toSecondsPart() + d.getNano() / 1_000_000_000.0) * 100) / 100.0;
        sb.append(seconds).append('s');
        return sb.toString();
    }

    public static List<Integer> rangeToIndex(String range) {
        slog.info(range);
        List<Integer> list = new ArrayList<>();

        String[] split = range.split(",");

        for (String s : split) {

            int b = 0;
            int e = 0;
            if (s.indexOf('-') > 0) {
                String[] r = s.split("-");
                switch (r.length) {
                    case 0:
                        list.add(-1);
                        break;
                    case 1:
                        b = Integer.parseInt(r[0]);
                        e = list.size();
                        break;
                    case 2:
                        b = Integer.parseInt(r[0]);
                        e = Integer.parseInt(r[1]);
                        break;
                    default:

                }
                for (int i = b; i <= e; i++) {
                    list.add(i);
                }

            } else {
                b = Integer.parseInt(s);
                list.add(b);
            }
        }
        return list;
    }

    public static boolean between(int i, int min, int max) {
        return i >= min && i <= max;
    }

    public static Stream<Node> toStream(NodeList nodeList) {
        Spliterator<Node> splt = Spliterators.spliterator(new NodeListIterator(nodeList), nodeList.getLength(),
                Spliterator.ORDERED | Spliterator.NONNULL);
        return StreamSupport.stream(splt, true);
    }

}
