package de.ibourk.cda;

import java.io.BufferedInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Streaming StAX parser for HL7 CDA R2 XML documents.
 *
 * <p>Hardened against XXE and DTD attacks (DTDs and external entities disabled, {@code DTD} events rejected),
 * enforces a byte size limit, rejects non-CDA roots, and records exact 1-based line numbers and XPaths.
 */
public final class CdaXmlParser {

    public static final String CDA_NAMESPACE = "urn:hl7-org:v3";
    public static final long DEFAULT_MAX_BYTES = 10L * 1024 * 1024; // 10 MiB

    private static final Set<String> CLINICAL_STATEMENTS = Set.of(
            "observation", "procedure", "substanceAdministration", "supply", "act", "encounter");
    private static final Set<String> EXTERNAL_REFERENCES = Set.of(
            "externalDocument", "externalAct", "externalObservation", "externalProcedure");
    private static final Set<String> REPEATING_CONTAINERS = Set.of(
            "component", "entry", "entryRelationship", "tr", "td", "th", "item", "paragraph", "content");

    private final long maxBytes;
    private final XMLInputFactory inputFactory;

    public CdaXmlParser() {
        this(DEFAULT_MAX_BYTES);
    }

    public CdaXmlParser(long maxBytes) {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive");
        }
        this.maxBytes = maxBytes;
        this.inputFactory = hardenedFactory();
    }

    public long maxBytes() {
        return maxBytes;
    }

    public ParsedDocument parse(Path path) throws CdaParseException, IOException {
        long size = Files.size(path);
        if (size > maxBytes) {
            throw new CdaParseException(
                    "File size (%d bytes) exceeds limit of %d bytes".formatted(size, maxBytes));
        }
        try (InputStream in = new BufferedInputStream(Files.newInputStream(path))) {
            return parse(in);
        }
    }

    public ParsedDocument parse(InputStream raw) throws CdaParseException {
        var bounded = new BoundedInputStream(raw, maxBytes);
        XMLStreamReader reader = null;
        try {
            reader = inputFactory.createXMLStreamReader(bounded);
            return readDocument(reader);
        } catch (XMLStreamException e) {
            Throwable cause = findSizeLimitCause(e);
            if (cause != null) {
                throw new CdaParseException(cause.getMessage(), 0, cause);
            }
            int line = e.getLocation() != null ? e.getLocation().getLineNumber() : 0;
            throw new CdaParseException("Malformed or disallowed XML: " + cleanMessage(e.getMessage()), line, e);
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (XMLStreamException ignored) {
                    // Best-effort close on reader.
                }
            }
        }
    }

    private ParsedDocument readDocument(XMLStreamReader reader) throws XMLStreamException, CdaParseException {
        String documentId = null;
        String languageCode = null;
        var idDefinitions = new ArrayList<ParsedDocument.IdDefinition>();
        var narrativeTextById = new HashMap<String, String>();
        var entryReferences = new ArrayList<ParsedDocument.EntryReference>();
        var codedNarrativeLinks = new ArrayList<ParsedDocument.CodedNarrativeLink>();
        var codedElements = new ArrayList<ParsedDocument.CodedElement>();
        var entryStatements = new ArrayList<ParsedDocument.EntryStatement>();
        var sections = new ArrayList<ParsedDocument.SectionInfo>();

        Deque<ElementFrame> elementStack = new ArrayDeque<>();
        Deque<SectionFrame> sectionStack = new ArrayDeque<>();
        Deque<StatementFrame> statementStack = new ArrayDeque<>();
        Deque<NarrativeIdCapture> narrativeCaptureStack = new ArrayDeque<>();

        boolean sawRoot = false;
        int entryDepth = 0;
        int narrativeDepth = 0;
        int externalRefDepth = 0;

        while (reader.hasNext()) {
            int event = reader.next();
            switch (event) {
                case XMLStreamConstants.DTD -> {
                    int line = reader.getLocation() != null ? reader.getLocation().getLineNumber() : 0;
                    throw new CdaParseException("DTD declarations are disallowed (XXE protection)", line);
                }
                case XMLStreamConstants.START_ELEMENT -> {
                    String localName = reader.getLocalName();
                    String ns = reader.getNamespaceURI() != null ? reader.getNamespaceURI() : "";
                    int line = reader.getLocation() != null ? reader.getLocation().getLineNumber() : 0;

                    if (!sawRoot) {
                        sawRoot = true;
                        if (!"ClinicalDocument".equals(localName) || !CDA_NAMESPACE.equals(ns)) {
                            throw new CdaParseException(
                                    "Not an HL7 CDA document: expected ClinicalDocument in namespace %s, found <%s> (xmlns='%s')"
                                            .formatted(CDA_NAMESPACE, localName, ns),
                                    line);
                        }
                    }

                    ElementFrame parent = elementStack.peek();
                    String xpath = buildXpath(parent, localName);
                    int depth = elementStack.size() + 1;
                    boolean isCda = CDA_NAMESPACE.equals(ns);

                    boolean startedSection = false;
                    boolean startedNarrative = false;
                    boolean startedEntry = false;
                    boolean startedStatement = false;
                    boolean startedExternalRef = false;
                    boolean startedNarrativeIdCapture = false;
                    String codedCode = null;
                    String codedDisplay = null;
                    boolean codedHasNullFlavor = false;

                    if (isCda) {
                        if (depth == 2 && "id".equals(localName) && documentId == null) {
                            documentId = formatDocumentId(
                                    reader.getAttributeValue(null, "root"),
                                    reader.getAttributeValue(null, "extension"));
                        } else if (depth == 2 && "languageCode".equals(localName) && languageCode == null) {
                            languageCode = reader.getAttributeValue(null, "code");
                        }

                        if ("section".equals(localName)) {
                            sectionStack.push(new SectionFrame(depth, xpath, line));
                            startedSection = true;
                        } else if ("text".equals(localName) && !sectionStack.isEmpty()
                                && sectionStack.peek().depth == depth - 1) {
                            sectionStack.peek().hasText = true;
                            narrativeDepth++;
                            startedNarrative = true;
                        } else if ("entry".equals(localName)) {
                            if (!sectionStack.isEmpty() && sectionStack.peek().depth == depth - 1) {
                                sectionStack.peek().directEntryCount++;
                            }
                            entryDepth++;
                            startedEntry = true;
                        } else if (EXTERNAL_REFERENCES.contains(localName)) {
                            externalRefDepth++;
                            startedExternalRef = true;
                        } else if (narrativeDepth > 0 && "renderMultiMedia".equals(localName)
                                && !sectionStack.isEmpty()) {
                            sectionStack.peek().hasNonEmptyNarrative = true;
                        }

                        if (entryDepth > 0 && externalRefDepth == 0 && CLINICAL_STATEMENTS.contains(localName)) {
                            if (!statementStack.isEmpty()) {
                                statementStack.peek().hasChildStatement = true;
                            }
                            boolean stmtNullFlavor = hasNonBlankAttr(reader, "nullFlavor");
                            statementStack.push(new StatementFrame(localName, stmtNullFlavor, xpath, line));
                            startedStatement = true;
                        }

                        // Entry text/reference or originalText/reference (excluding externalDocument/text/reference attachments)
                        if (entryDepth > 0 && externalRefDepth == 0 && "reference".equals(localName) && parent != null
                                && ("text".equals(parent.localName) || "originalText".equals(parent.localName))) {
                            int attrIdx = findAttributeIndex(reader, "value");
                            boolean hasValueAttr = attrIdx >= 0;
                            String rawValue = hasValueAttr ? reader.getAttributeValue(attrIdx) : null;
                            String currentSectionXpath = sectionStack.isEmpty() ? null : sectionStack.peek().xpath;
                            entryReferences.add(new ParsedDocument.EntryReference(
                                    rawValue, hasValueAttr, currentSectionXpath, xpath, line));
                            if (!statementStack.isEmpty()) {
                                statementStack.peek().hasNarrativeReference = true;
                            }
                            // Direct originalText/reference on a coded element with @displayName -> track for drift check.
                            if ("originalText".equals(parent.localName) && rawValue != null && rawValue.startsWith("#")
                                    && rawValue.length() > 1 && elementStack.size() >= 2) {
                                ElementFrame grandparent = peekSecond(elementStack);
                                if (grandparent != null && !grandparent.codedHasNullFlavor
                                        && isNonBlank(grandparent.codedDisplay)) {
                                    codedNarrativeLinks.add(new ParsedDocument.CodedNarrativeLink(
                                            grandparent.localName,
                                            grandparent.codedCode,
                                            grandparent.codedDisplay,
                                            rawValue.substring(1),
                                            xpath,
                                            line));
                                }
                            }
                        }

                        // Coded elements: @code with @codeSystem or @codeSystemName
                        String code = reader.getAttributeValue(null, "code");
                        String codeSystem = reader.getAttributeValue(null, "codeSystem");
                        String codeSystemName = reader.getAttributeValue(null, "codeSystemName");
                        if (isNonBlank(code) && (isNonBlank(codeSystem) || isNonBlank(codeSystemName))) {
                            boolean hasNullFlavor = hasNonBlankAttr(reader, "nullFlavor");
                            String displayName = reader.getAttributeValue(null, "displayName");
                            codedCode = code;
                            codedDisplay = displayName;
                            codedHasNullFlavor = hasNullFlavor;
                            codedElements.add(new ParsedDocument.CodedElement(
                                    localName,
                                    code,
                                    isNonBlank(codeSystem) ? codeSystem : codeSystemName,
                                    displayName,
                                    hasNullFlavor,
                                    xpath,
                                    line));
                            if (!hasNullFlavor && !statementStack.isEmpty()) {
                                statementStack.peek().hasCodedElement = true;
                            }
                        }
                    }

                    // Collect ID attribute anywhere in the document (narrativeDepth already includes section/text).
                    String idAttr = reader.getAttributeValue(null, "ID");
                    if (idAttr != null && !idAttr.isEmpty()) {
                        boolean inNarrative = narrativeDepth > 0;
                        String currentSectionXpath = sectionStack.isEmpty() ? null : sectionStack.peek().xpath;
                        idDefinitions.add(new ParsedDocument.IdDefinition(
                                idAttr, inNarrative, currentSectionXpath, xpath, line));
                        if (inNarrative) {
                            narrativeCaptureStack.push(new NarrativeIdCapture(idAttr));
                            startedNarrativeIdCapture = true;
                        }
                    }

                    elementStack.push(new ElementFrame(
                            localName, xpath, startedSection, startedNarrative, startedEntry, startedStatement,
                            startedExternalRef, startedNarrativeIdCapture, codedCode, codedDisplay, codedHasNullFlavor));
                }
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                    if (narrativeDepth > 0 && !sectionStack.isEmpty() && !sectionStack.peek().hasNonEmptyNarrative) {
                        if (!reader.isWhiteSpace()) {
                            sectionStack.peek().hasNonEmptyNarrative = true;
                        }
                    }
                    if (!narrativeCaptureStack.isEmpty()) {
                        String text = reader.getText();
                        if (text != null && !text.isEmpty()) {
                            for (NarrativeIdCapture cap : narrativeCaptureStack) {
                                if (cap.text.length() < 512) {
                                    cap.text.append(text);
                                }
                            }
                        }
                    }
                }
                case XMLStreamConstants.END_ELEMENT -> {
                    ElementFrame frame = elementStack.pop();
                    if (frame.startedNarrativeIdCapture) {
                        NarrativeIdCapture cap = narrativeCaptureStack.pop();
                        String collapsed = cap.text.toString().replaceAll("\\s+", " ").trim();
                        if (!collapsed.isEmpty()) {
                            narrativeTextById.putIfAbsent(cap.id, collapsed);
                        }
                    }
                    if (frame.startedExternalRef) {
                        externalRefDepth--;
                    }
                    if (frame.startedStatement) {
                        StatementFrame stmt = statementStack.pop();
                        if (!stmt.hasChildStatement) {
                            entryStatements.add(new ParsedDocument.EntryStatement(
                                    stmt.elementName,
                                    stmt.hasCodedElement,
                                    stmt.hasNarrativeReference,
                                    stmt.hasNullFlavor,
                                    stmt.xpath,
                                    stmt.line));
                        }
                    }
                    if (frame.startedEntry) {
                        entryDepth--;
                    }
                    if (frame.startedNarrative) {
                        narrativeDepth--;
                    }
                    if (frame.startedSection) {
                        SectionFrame sec = sectionStack.pop();
                        sections.add(new ParsedDocument.SectionInfo(
                                sec.hasText, sec.hasNonEmptyNarrative, sec.directEntryCount, sec.xpath, sec.line));
                    }
                }
                default -> {
                    // Comments, processing instructions, etc. are ignored.
                }
            }
        }

        if (!sawRoot) {
            throw new CdaParseException("Empty XML document");
        }

        return new ParsedDocument(
                documentId,
                languageCode,
                List.copyOf(idDefinitions),
                Map.copyOf(narrativeTextById),
                List.copyOf(entryReferences),
                List.copyOf(codedNarrativeLinks),
                List.copyOf(codedElements),
                List.copyOf(entryStatements),
                List.copyOf(sections));
    }

    private static XMLInputFactory hardenedFactory() {
        XMLInputFactory factory = XMLInputFactory.newInstance();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        setIfSupported(factory, XMLConstants.ACCESS_EXTERNAL_DTD, "");
        setIfSupported(factory, XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        setIfSupported(factory, XMLConstants.FEATURE_SECURE_PROCESSING, true);
        return factory;
    }

    private static void setIfSupported(XMLInputFactory factory, String name, Object value) {
        if (factory.isPropertySupported(name)) {
            factory.setProperty(name, value);
        }
    }

    private static String buildXpath(ElementFrame parent, String localName) {
        if (parent == null) {
            return "/" + localName;
        }
        int index = parent.childCounts.merge(localName, 1, Integer::sum);
        String segment = (index > 1 || REPEATING_CONTAINERS.contains(localName))
                ? localName + "[" + index + "]"
                : localName;
        return parent.xpath + "/" + segment;
    }

    private static int findAttributeIndex(XMLStreamReader reader, String localName) {
        int count = reader.getAttributeCount();
        for (int i = 0; i < count; i++) {
            String ns = reader.getAttributeNamespace(i);
            if ((ns == null || ns.isEmpty()) && localName.equals(reader.getAttributeLocalName(i))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean hasNonBlankAttr(XMLStreamReader reader, String name) {
        return isNonBlank(reader.getAttributeValue(null, name));
    }

    private static boolean isNonBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String formatDocumentId(String root, String extension) {
        if (!isNonBlank(root) && !isNonBlank(extension)) {
            return null;
        }
        if (isNonBlank(root) && isNonBlank(extension)) {
            return root + "^" + extension;
        }
        return isNonBlank(root) ? root : extension;
    }

    private static Throwable findSizeLimitCause(XMLStreamException e) {
        Throwable cur = e.getNestedException() != null ? e.getNestedException() : e.getCause();
        while (cur != null) {
            if (cur instanceof SizeLimitExceededException) {
                return cur;
            }
            cur = cur.getCause();
        }
        return null;
    }

    private static String cleanMessage(String raw) {
        if (raw == null || raw.isBlank()) {
            return "invalid XML syntax";
        }
        return raw.replaceAll("\\s+", " ").trim();
    }

    private static ElementFrame peekSecond(Deque<ElementFrame> stack) {
        var it = stack.iterator();
        if (!it.hasNext()) {
            return null;
        }
        it.next();
        return it.hasNext() ? it.next() : null;
    }

    private static final class NarrativeIdCapture {
        final String id;
        final StringBuilder text = new StringBuilder();

        NarrativeIdCapture(String id) {
            this.id = id;
        }
    }

    private static final class ElementFrame {
        final String localName;
        final String xpath;
        final boolean startedSection;
        final boolean startedNarrative;
        final boolean startedEntry;
        final boolean startedStatement;
        final boolean startedExternalRef;
        final boolean startedNarrativeIdCapture;
        final String codedCode;
        final String codedDisplay;
        final boolean codedHasNullFlavor;
        final Map<String, Integer> childCounts = new HashMap<>();

        ElementFrame(String localName, String xpath, boolean startedSection, boolean startedNarrative,
                boolean startedEntry, boolean startedStatement, boolean startedExternalRef,
                boolean startedNarrativeIdCapture, String codedCode, String codedDisplay, boolean codedHasNullFlavor) {
            this.localName = localName;
            this.xpath = xpath;
            this.startedSection = startedSection;
            this.startedNarrative = startedNarrative;
            this.startedEntry = startedEntry;
            this.startedStatement = startedStatement;
            this.startedExternalRef = startedExternalRef;
            this.startedNarrativeIdCapture = startedNarrativeIdCapture;
            this.codedCode = codedCode;
            this.codedDisplay = codedDisplay;
            this.codedHasNullFlavor = codedHasNullFlavor;
        }
    }

    private static final class SectionFrame {
        final int depth;
        final String xpath;
        final int line;
        boolean hasText;
        boolean hasNonEmptyNarrative;
        int directEntryCount;

        SectionFrame(int depth, String xpath, int line) {
            this.depth = depth;
            this.xpath = xpath;
            this.line = line;
        }
    }

    private static final class StatementFrame {
        final String elementName;
        final boolean hasNullFlavor;
        final String xpath;
        final int line;
        boolean hasCodedElement;
        boolean hasNarrativeReference;
        boolean hasChildStatement;

        StatementFrame(String elementName, boolean hasNullFlavor, String xpath, int line) {
            this.elementName = elementName;
            this.hasNullFlavor = hasNullFlavor;
            this.xpath = xpath;
            this.line = line;
        }
    }

    private static final class SizeLimitExceededException extends IOException {
        SizeLimitExceededException(long limit) {
            super("Input exceeds size limit of " + limit + " bytes");
        }
    }

    private static final class BoundedInputStream extends FilterInputStream {
        private final long maxBytes;
        private long readCount;

        BoundedInputStream(InputStream in, long maxBytes) {
            super(in);
            this.maxBytes = maxBytes;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b != -1 && ++readCount > maxBytes) {
                throw new SizeLimitExceededException(maxBytes);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) {
                readCount += n;
                if (readCount > maxBytes) {
                    throw new SizeLimitExceededException(maxBytes);
                }
            }
            return n;
        }
    }
}
