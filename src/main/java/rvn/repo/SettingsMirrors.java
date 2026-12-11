package rvn.repo;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import rvn.Globals;

/**
 * Ingests Maven settings.xml {@code <mirrors>} into the proxy redirect
 * state, the same way {@code repositoryRedirects} entries in .rvn.json
 * are. A mirror of {@code *} or {@code external:*} enables the wildcard
 * fallback ({@code Globals.repositoryWildcardFallback}) - every repository
 * request falls back to searching the configured {@code repositories}
 * paths. Mirrors keyed by repository id cannot be mapped to a URL prefix
 * without the project's repository declarations, so they are logged only.
 *
 * @author wozza
 */
public final class SettingsMirrors {

    private static final Logger log = LoggerFactory.getLogger(SettingsMirrors.class);

    private SettingsMirrors() {
    }

    /** ingest the mirrors declared in a maven settings.xml, if present */
    public static void ingest(Path settingsXml) {
        if (settingsXml == null || !Files.isRegularFile(settingsXml)) {
            return;
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            // no DTDs / external entities - settings.xml is trusted but cheap to guard
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setExpandEntityReferences(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Element root = builder.parse(settingsXml.toFile()).getDocumentElement();
            NodeList mirrors = root.getElementsByTagName("mirror");
            for (int i = 0; i < mirrors.getLength(); i++) {
                Element mirror = (Element) mirrors.item(i);
                String id = childText(mirror, "id");
                String mirrorOf = childText(mirror, "mirrorOf");
                String url = childText(mirror, "url");
                if (mirrorOf != null && (mirrorOf.equals("*") || mirrorOf.startsWith("external:"))) {
                    Globals.repositoryWildcardFallback = true;
                    log.info("settings.xml mirror {} of {} enables wildcard fallback", id, url);
                } else {
                    log.debug("settings.xml mirror {} mirrorOf={} url={}", id, mirrorOf, url);
                }
            }
        } catch (Exception x) {
            log.warn("reading mirrors from {} - {}", settingsXml, x.getMessage());
        }
    }

    private static String childText(Element parent, String tag) {
        NodeList list = parent.getElementsByTagName(tag);
        if (list.getLength() == 0) {
            return null;
        }
        String text = list.item(0).getTextContent();
        return text == null ? null : text.trim();
    }
}
