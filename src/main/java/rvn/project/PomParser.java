package rvn.project;
import rvn.config.Config;
import rvn.util.DefaultExceptionMessage;
import rvn.Rvn;
import rvn.Globals;

import static rvn.util.DefaultExceptionMessage.ofX;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import org.xml.sax.ext.DefaultHandler2;

/**
 * Extracts NVV coordinates, properties and dependencies from maven poms.
 * Extracted from {@link Project} - owns all the DOM/XPath reading.
 *
 * @author wozza
 */
public class PomParser {

    private final Logger log = LoggerFactory.getLogger(this.getClass());

    private static List<String> pomFileNames = new ArrayList<>(Arrays.asList(new String[]{"pom.xml", "pom.yml", ".*.pom$"}));

    public static boolean isPom(Path path) {
        return pomFileNames.stream().filter(s -> path.toAbsolutePath().toString().matches(s) || path.toAbsolutePath().toString().endsWith(s)).findFirst().isPresent();
    }

    private final XPath xPath = XPathFactory.newInstance().newXPath();

    public Document loadPom(Path path)
            throws SAXException, XPathExpressionException, IOException, ParserConfigurationException {
        DocumentBuilderFactory builderFactory = DocumentBuilderFactory.newInstance();
        DocumentBuilder builder = builderFactory.newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler2());
        Document xmlDocument = builder.parse(path.toFile());
        return xmlDocument;
    }

    public NVV nvvFrom(Path path)
            throws XPathExpressionException, SAXException, IOException, ParserConfigurationException {
        Document xmlDocument = loadPom(path);
        return nvvFrom(xmlDocument).with(path);
    }

    public NVV nvvFrom(Document xmlDocument) throws XPathExpressionException {

        Node project = (Node) xPath.compile("/project").evaluate(xmlDocument, XPathConstants.NODE);

        NVV nvv = nvvFrom(project);

        return nvv;
    }

    Node projectFrom(Path path)
            throws XPathExpressionException, IOException, ParserConfigurationException, SAXException {
        Document xmlDocument = loadPom(path);
        return projectFrom(xmlDocument);
    }

    Node projectFrom(Document xmlDocument) throws XPathExpressionException {
        Node project = (Node) xPath.compile("/project").evaluate(xmlDocument, XPathConstants.NODE);
        return project;
    }

    //TODO load NODE From
    public Map<String, String> propertiesFrom(NVV nvv) {

        if (Globals.properties.containsKey(nvv)) {
            return Globals.properties.get(nvv);
        }

        //TODO get properties from repoArtifacts too
        Path pom = Globals.buildArtifact.getOrDefault(nvv, Globals.repoArtifact.get(nvv));

        if (pom != null) {

            try {
                return propertiesFrom(pom); //TODO move to resolve
            } catch (Exception ex) {
                log.error("{}", ofX(ex));
            }
        }

        return Collections.EMPTY_MAP;
    }

    public Map<String, String> propertiesFrom(Path path)
            throws XPathExpressionException, SAXException, IOException, ParserConfigurationException {
        return propertiesFrom(projectFrom(path));
    }

    public Map<String, String> propertiesFrom(Node context) throws XPathExpressionException {
        Map<String, String> result = new HashMap<>();
        NodeList propSet = (NodeList) xPath.compile("//properties/node()").evaluate(context, XPathConstants.NODESET);

        for (int i = 0; i < propSet.getLength(); i++) {
            if (Node.ELEMENT_NODE == propSet.item(i).getNodeType()) {
                String name = propSet.item(i).getNodeName();
                String value = ((Element) propSet.item(i)).getTextContent();
                result.put(name, value);
            }
        }

        //log.info(result.toString());
        return result;
    }

    public NVV nvvFrom(Node context) throws XPathExpressionException {
        NVV nvv = new NVV(xPath.compile("artifactId").evaluate(context).trim(), xPath.compile("groupId").evaluate(context).trim(), xPath.compile("version").evaluate(context).trim());

        if ("pom".equals(xPath.compile("packaging").evaluate(context).trim())) {
            nvv.isParent = true;
        }

        nvv.classifier = xPath.compile("packaging|classifer").evaluate(context).trim();
        nvv.classifier = nvv.classifier.isBlank() ? null : nvv.classifier;
        return nvv;
    }

    public NVV nvvParent(NVV nvv, Document xmlDocument) {
        NVV parentNvv = null;
        try {
            Node parent = (Node) xPath.compile("/project/parent").evaluate(xmlDocument, XPathConstants.NODE);
            if (parent != null) {
                parentNvv = nvvFrom(parent);
                nvv.parent = parentNvv;
                parentNvv.isParent = true;
                if (nvv.vendor.isEmpty() && !parentNvv.vendor.isEmpty()) {
                    nvv.vendor = parentNvv.vendor;
                }
                if (nvv.version.isEmpty() && !parentNvv.version.isEmpty()) {
                    nvv.version = parentNvv.version;
                }

            }

        } catch (Exception e) {
            log.warn("parent fail {} {}", nvv, e.getMessage());
        }
        log.debug("{} with parent {}", nvv, parentNvv);
        return parentNvv;
    }

    public NVV processDependency(Node n, NVV proj) {
        Config config = Config.getConfig(proj);

        if (!config.processPluginMap.getOrDefault(proj, Globals.config.processPlugin) && n.getParentNode().getParentNode().getNodeName().equals("plugin")) {
            return null;
        }

        try {
            NVV nvv = nvvFrom(n);
            // ${project.*} placeholders in groupId etc. are resolved by maven
            // against the depending project's own coordinates - do the same so
            // deps match tracked projects in buildIndex
            nvv.vendor = resolveProjectProps(nvv.vendor, proj);
            nvv.version = resolveProjectProps(nvv.version, proj);
            nvv.name = resolveProjectProps(nvv.name, proj);
            nvv.project = proj;
            //log.info(String.format(proj.toString() + " depends on %1$s", nvv.toString()));
            //log.info(n.getParentNode().getParentNode().getNodeName());
            return nvv;
        } catch (XPathExpressionException ex) {
            log.error("{}", ofX(ex));
        }
        return null;
    }

    private String resolveProjectProps(String value, NVV proj) {
        if (value == null || !value.contains("${")) {
            return value;
        }
        String resolved = value;
        if (!containsPlaceholder(proj.vendor)) {
            resolved = resolved.replace("${project.groupId}", proj.vendor);
        }
        if (!containsPlaceholder(proj.version)) {
            resolved = resolved.replace("${project.version}", proj.version);
        }
        if (!containsPlaceholder(proj.name)) {
            resolved = resolved.replace("${project.artifactId}", proj.name);
        }
        return resolved;
    }

    private boolean containsPlaceholder(String value) {
        return value != null && value.contains("${");
    }

    public NodeList dependencies(Document xmlDocument) throws XPathExpressionException {
        return (NodeList) xPath.compile("//dependencies[not(ancestor::dependencyManagement)]/dependency").evaluate(xmlDocument, XPathConstants.NODESET);
    }

    public NodeList plugins(Document xmlDocument) throws XPathExpressionException {
        return (NodeList) xPath.compile("//plugin").evaluate(xmlDocument, XPathConstants.NODESET);
    }

    public NodeList modules(Document xmlDocument) throws XPathExpressionException {
        return (NodeList) xPath.compile("//modules/module").evaluate(xmlDocument, XPathConstants.NODESET);
    }
}
