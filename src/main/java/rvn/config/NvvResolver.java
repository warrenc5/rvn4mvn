package rvn.config;
import rvn.project.Project;
import rvn.project.NVV;
import rvn.Globals;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.stream.Stream;
import static java.util.stream.Collectors.toList;
import static rvn.Globals.projects;

/**
 * Resolves maven GAV coordinates: property interpolation, parent/version
 * inheritance. Extracted from {@link Project}.
 *
 * @author wozza
 */
public class NvvResolver {

    private final Logger log = LoggerFactory.getLogger(this.getClass());

    private final Pattern p = Pattern.compile("\\$\\{([-a-zA-Z0-9_\\.]+)}");

    public void resolveParents() {
    }

    public void resolveParent(NVV nvv) {
        if (nvv.parent != null) {
            Optional<NVV> parent = projects.keySet().stream().filter(n2 -> n2.equals(nvv.parent)).findFirst();
            if (parent.isPresent()) {
                log.debug("resolved parent {}", parent.get());
                resolveParent(parent.get());
                nvv.parent = parent.get();
            } else {
                log.debug("can't resolved parent {}", nvv.parent);
            }
        }
    }

    public void resolve(Stream<NVV> nvvs) {
        List<NVV> nvvsList = nvvs.collect(toList());
        nvvsList.forEach(nvv -> {
            NVV nvvR = resolveGAV(nvv);
            log.debug("{} {} {} {}", nvv, nvvR, nvvR.parent, nvv.path);
        });

        nvvsList.forEach(nvv -> resolveParent(nvv));
    }

    public NVV resolveGAV(NVV nvv) {
        if (nvv.resolved) {
            return nvv;
        }

        NVV parentNvv = nvv.parent;

        if (parentNvv != null) {
            this.resolveGAV(parentNvv);
        }

        NVV projectNvv = nvv.project;

        if (projectNvv != null && !projectNvv.equals(nvv)) {
            this.resolveGAV(projectNvv);
        }

        if (p.matcher(nvv.name).find()) {
            nvv.name = interpolate(nvv, nvv.name);
        }

        if (nvv.vendor == null || nvv.vendor.isBlank()) {
            if (parentNvv != null) {
                nvv.vendor = parentNvv.vendor;
            }
        } else if (p.matcher(nvv.vendor).find()) {
            nvv.vendor = interpolate(nvv, nvv.vendor);
        }

        if (nvv.version == null || nvv.version.isBlank()) {
            if (parentNvv != null) {
                nvv.version = parentNvv.version;
            }
        } else if (p.matcher(nvv.version).find()) {
            nvv.version = interpolate(nvv, nvv.version);
        }

        nvv.resolveVersion(nvv.version);

        nvv.resolved = true;

        nvv.deps.forEach(nvv2 -> {
            resolveGAV(nvv2);
        });

        return nvv;
    }

    private String interpolate(NVV nvv, String value) {
        Matcher matcher = p.matcher(value);

        StringBuffer output = new StringBuffer();

        while (matcher.find()) {
            String name = matcher.group(1);
            String newValue = null;

            if (nvv.parent != null) {
                if ("project.parent.groupId".equals(name)) {
                    newValue = nvv.parent.vendor;
                }
                if ("project.parent.artifactId".equals(name)) {
                    newValue = nvv.parent.name;
                }
                if ("project.parent.version".equals(name)) {
                    newValue = nvv.parent.version;
                }
            }
            if (nvv.project != null) {
                if ("project.groupId".equals(name)) {
                    newValue = nvv.project.vendor;
                }
                if ("project.artifactId".equals(name)) {
                    newValue = nvv.project.name;
                }
                if ("project.version".equals(name)) {
                    newValue = nvv.project.version;
                }
                if ("pom.groupId".equals(name)) {
                    newValue = nvv.project.vendor;
                }
                if ("pom.artifactId".equals(name)) {
                    newValue = nvv.project.name;
                }
                if ("pom.version".equals(name)) {
                    newValue = nvv.project.version;
                }
            }

            if (newValue == null) {
                if (System.getProperties().containsKey(name)) {
                    newValue = System.getProperties().getProperty(name);
                } else if (nvv.properties.containsKey(name)) {
                    newValue = nvv.properties.get(name);
                } else if (nvv.project != null && nvv.project.properties.containsKey(name)) {
                    newValue = nvv.project.properties.get(name);
                } else {
                    NVV parentNvv = nvv.parent;

                    if (parentNvv != null) {
                        newValue = this.interpolate(parentNvv, value);
                    }
                }
            }

            if (newValue != null) {
                try {
                    matcher.appendReplacement(output, newValue);
                } catch (Exception x) {
                    log.warn("warn int {} {}", nvv, value);
                }
            }
        }
        matcher.appendTail(output);
        log.debug("int {} {}", nvv, output);
        return output.toString();
    }
}