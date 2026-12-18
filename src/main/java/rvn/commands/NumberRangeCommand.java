package rvn.commands;
import rvn.project.NVV;

import static java.lang.Boolean.FALSE;
import static java.lang.Boolean.TRUE;
import java.util.HashSet;
import java.util.List;
import java.util.Scanner;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import rvn.build.BuildIt;
import rvn.Rvn;
import rvn.Globals;
import static rvn.Globals.buildIndex;

public class NumberRangeCommand extends CommandHandler {

    public NumberRangeCommand() {
        super(BuildCommands.GROUP, "numberRange", "(\\d+)-(\\d+)([!`])?", "1`,3-5", "Builds the given project with the commands. To rebuild last use `,  To list commands omit the second argument.");
    }

    @Override
    public boolean matches(String command) {
        // tokens of digits, commas, ranges and ! ` directives e.g. 1`,3-5
        return (command != null && command.trim().matches("[0-9][0-9,\\-`!]*")) || super.matches(command);
    }

    @Override
    public Boolean execute(String command) {
            BuildIt buildIt = Rvn.getBuildIt();
            Scanner scanner = new Scanner(command);
            scanner.useDelimiter(Pattern.compile(","));

            Logger log = LoggerFactory.getLogger(NumberRangeCommand.class);
            log.info("{}", command);

            Integer cmdIndex = null;
            Set<NVV> nvvs = new HashSet<>();

            while (scanner.hasNext()) {
                String token = scanner.next().trim();

                Matcher matcher = null;

                int start = 0, end = 0;
                String directive = "";
                if ((matcher = Pattern.compile("(\\d+)([!`])?").matcher(token)).matches()) {
                    start = Integer.parseInt(matcher.group(1));
                    end = start;
                    directive = matcher.group(2);
                } else if ((matcher = Pattern.compile("(\\d+)-(\\d+)([!`])?").matcher(token)).matches()) {
                    start = Integer.parseInt(matcher.group(1));
                    end = Integer.parseInt(matcher.group(2));
                    directive = matcher.group(3);
                }
                if (Globals.buildIndex.size() <= start) {
                    log.warn("not enough projects max is {}", (start = Globals.buildIndex.size()));
                    return TRUE;
                }

                for (int index = start; index <= end; index++) {
                    NVV nvv = buildIndex.get(index);

                    if (nvv != null) {
                        nvvs.add(nvv);
                    }
                }
            }
            try {
                buildIt.lock.acquire();
            } catch (InterruptedException ex) {
                return FALSE;
            }
            // route through the dependency graph so building a project also
            // queues its downstream dependants (buildACommand would bypass it)
            buildIt.build(nvvs.toArray(new NVV[0]));

            buildIt.lock.release();

            return TRUE;
    }

    @Override
    public List<String> completions(String input) {
        List<String> candidates = super.completions(input);
        if (input == null || input.matches("[0-9]*")) {
            addBuildIndexCompletions(candidates, input == null ? "" : input);
        }
        return candidates;
    }
}
/**
                String cmd = null;

                if ("`".equals(directive)) {
                    cmd = previousCmdIdx.get(index);
                } else {
                    cmd = directive;
                    previousCmdIdx.put(index, cmd);
                }

                List<Integer> rangeIdx = rangeToIndex(cmd);
 for (Integer cmdIdx : rangeIdx) {
                    cmd = commands.get(cmdIdx);
                    log.info(cmd);
                    if ("!".equals(matcher.group(2))) {
                        Rvn.getConfigFactory().toggleCommand(nvv, cmd);
                    } else {
                        buildIt.buildACommand(nvv, cmd);
                    }
                }
                buildIt.lock.release();
            } else {

                AtomicInteger i = new AtomicInteger();
                commands.stream()
                        .forEach(s -> log.info(i.getAndIncrement() + " " + s));
            }

            return TRUE;
        }
        return FALSE;
    }

);
    }
         }
 */
