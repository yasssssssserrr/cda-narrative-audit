package de.ibourk.cda;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.namespace.NamespaceContext;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpression;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Lightweight ISO Schematron ({@code http://purl.oclc.org/dsdl/schematron}) validator
 * powered by standard JDK XPath ({@code --schematron <rules.sch>}).
 *
 * <p>Evaluates {@code <pattern><rule context="..."><assert test="..."> / <report test="...">}
 * with XXE/DTD disabled and distinguishes {@code error} ({@link Rule#CDA_S001}) from
 * {@code warning}/{@code warn} ({@link Rule#CDA_S002}) via {@code @role} or {@code @flag}.
 */
public final class SchematronValidator {

    public static final String SCHEMATRON_NS = "http://purl.oclc.org/dsdl/schematron";

    private record Assertion(boolean isReport, XPathExpression testExpr, Rule rule, String idPrefix, String message) {
    }

    private record CompiledRule(XPathExpression contextExpr, List<Assertion> assertions) {
    }

    private final List<CompiledRule> rules;
    private final NamespaceContext nsContext;

    public SchematronValidator(Path schPath) throws IOException, CdaParseException {
        Document schDoc = parseHardenedDom(schPath);
        Element root = schDoc.getDocumentElement();
        if (root == null || !"schema".equals(root.getLocalName())) {
            throw new CdaParseException("Not a valid Schematron file: expected <schema> root");
        }

        Map<String, String> prefixToUri = new HashMap<>();
        prefixToUri.put("cda", CdaXmlParser.CDA_NAMESPACE);
        prefixToUri.put("hl7", CdaXmlParser.CDA_NAMESPACE);
        prefixToUri.put("xsi", "http://www.w3.org/2001/XMLSchema-instance");
        prefixToUri.put("sdtc", "urn:hl7-org:sdtc");

        NodeList nsNodes = schDoc.getElementsByTagNameNS("*", "ns");
        for (int i = 0; i < nsNodes.getLength(); i++) {
            Element ns = (Element) nsNodes.item(i);
            String prefix = ns.getAttribute("prefix");
            String uri = ns.getAttribute("uri");
            if (!prefix.isBlank() && !uri.isBlank()) {
                prefixToUri.put(prefix.trim(), uri.trim());
            }
        }
        this.nsContext = new MapNamespaceContext(prefixToUri);

        XPath xpath = XPathFactory.newInstance().newXPath();
        xpath.setNamespaceContext(nsContext);

        var compiled = new ArrayList<CompiledRule>();
        NodeList ruleNodes = schDoc.getElementsByTagNameNS("*", "rule");
        for (int i = 0; i < ruleNodes.getLength(); i++) {
            Element ruleEl = (Element) ruleNodes.item(i);
            String context = ruleEl.getAttribute("context");
            if (context == null || context.isBlank()) {
                continue;
            }
            XPathExpression contextExpr;
            try {
                contextExpr = xpath.compile(normalizeContext(context.trim()));
            } catch (XPathExpressionException e) {
                throw new CdaParseException("Invalid Schematron rule context '" + context + "': " + e.getMessage());
            }

            var assertions = new ArrayList<Assertion>();
            for (Node n = ruleEl.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (!(n instanceof Element el)) {
                    continue;
                }
                String local = el.getLocalName();
                if (!"assert".equals(local) && !"report".equals(local)) {
                    continue;
                }
                String test = el.getAttribute("test");
                if (test == null || test.isBlank()) {
                    continue;
                }
                XPathExpression testExpr;
                try {
                    testExpr = xpath.compile(test.trim());
                } catch (XPathExpressionException e) {
                    throw new CdaParseException("Invalid Schematron test '" + test + "': " + e.getMessage());
                }
                Rule targetRule = isWarning(el) ? Rule.CDA_S002 : Rule.CDA_S001;
                String id = el.getAttribute("id");
                String prefix = (id != null && !id.isBlank()) ? "[" + id.trim() + "] " : "";
                String msg = el.getTextContent() != null
                        ? el.getTextContent().replaceAll("\\s+", " ").trim()
                        : "Schematron constraint failed";
                assertions.add(new Assertion("report".equals(local), testExpr, targetRule, prefix, msg));
            }
            if (!assertions.isEmpty()) {
                compiled.add(new CompiledRule(contextExpr, List.copyOf(assertions)));
            }
        }
        this.rules = List.copyOf(compiled);
    }

    public List<Finding> validate(Path xmlFile) throws IOException, CdaParseException {
        Document doc = parseHardenedDom(xmlFile);
        var findings = new ArrayList<Finding>();
        for (CompiledRule rule : rules) {
            NodeList matches;
            try {
                matches = (NodeList) rule.contextExpr().evaluate(doc, XPathConstants.NODESET);
            } catch (XPathExpressionException e) {
                throw new CdaParseException("Schematron context evaluation error: " + e.getMessage(), 0, e);
            }
            for (int i = 0; i < matches.getLength(); i++) {
                Node ctxNode = matches.item(i);
                for (Assertion a : rule.assertions()) {
                    boolean result;
                    try {
                        result = (Boolean) a.testExpr().evaluate(ctxNode, XPathConstants.BOOLEAN);
                    } catch (XPathExpressionException e) {
                        throw new CdaParseException("Schematron test evaluation error: " + e.getMessage(), 0, e);
                    }
                    boolean triggered = a.isReport() ? result : !result;
                    if (triggered) {
                        findings.add(new Finding(
                                a.rule(),
                                xpathOf(ctxNode),
                                0,
                                a.idPrefix() + a.message()));
                    }
                }
            }
        }
        return List.copyOf(findings);
    }

    private static String normalizeContext(String context) {
        if (context.startsWith("/")) {
            return context;
        }
        return "//" + context;
    }

    private static boolean isWarning(Element el) {
        String role = (el.getAttribute("role") + " " + el.getAttribute("flag")).toLowerCase(Locale.ROOT);
        return role.contains("warn") || role.contains("info") || role.contains("should");
    }

    private static Document parseHardenedDom(Path path) throws IOException, CdaParseException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            try (var in = Files.newInputStream(path)) {
                return factory.newDocumentBuilder().parse(in);
            }
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("XML parser configuration failed", e);
        } catch (SAXException e) {
            throw new CdaParseException("Invalid XML in Schematron validation: " + e.getMessage(), 0, e);
        }
    }

    private static String xpathOf(Node node) {
        var parts = new ArrayList<String>();
        Node cur = node;
        while (cur != null && cur.getNodeType() == Node.ELEMENT_NODE) {
            String name = cur.getLocalName() != null ? cur.getLocalName() : cur.getNodeName();
            int index = 1;
            int totalSame = 0;
            Node parent = cur.getParentNode();
            if (parent != null) {
                for (Node sib = parent.getFirstChild(); sib != null; sib = sib.getNextSibling()) {
                    if (sib.getNodeType() == Node.ELEMENT_NODE) {
                        String sn = sib.getLocalName() != null ? sib.getLocalName() : sib.getNodeName();
                        if (name.equals(sn)) {
                            totalSame++;
                            if (sib == cur) {
                                index = totalSame;
                            }
                        }
                    }
                }
            }
            parts.add(totalSame > 1 ? name + "[" + index + "]" : name);
            cur = parent;
        }
        if (parts.isEmpty()) {
            return "/";
        }
        var sb = new StringBuilder();
        for (int i = parts.size() - 1; i >= 0; i--) {
            sb.append('/').append(parts.get(i));
        }
        return sb.toString();
    }

    private record MapNamespaceContext(Map<String, String> prefixToUri) implements NamespaceContext {
        @Override
        public String getNamespaceURI(String prefix) {
            return prefixToUri.getOrDefault(prefix, XMLConstants.NULL_NS_URI);
        }

        @Override
        public String getPrefix(String namespaceURI) {
            return prefixToUri.entrySet().stream()
                    .filter(e -> e.getValue().equals(namespaceURI))
                    .map(Map.Entry::getKey)
                    .findFirst()
                    .orElse(null);
        }

        @Override
        public Iterator<String> getPrefixes(String namespaceURI) {
            return prefixToUri.entrySet().stream()
                    .filter(e -> e.getValue().equals(namespaceURI))
                    .map(Map.Entry::getKey)
                    .iterator();
        }
    }
}
