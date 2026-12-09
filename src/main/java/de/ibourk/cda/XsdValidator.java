package de.ibourk.cda;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * Optional XML Schema (XSD) validator for user-supplied CDA R2 / C-CDA / ELGA schemas ({@code --xsd <file.xsd>}).
 * Hardened with {@code FEATURE_SECURE_PROCESSING} and local-file-only schema resolution (no network access).
 */
public final class XsdValidator {

    private final Schema schema;

    public XsdValidator(Path xsdPath) throws SAXException {
        SchemaFactory factory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        // Allow local file includes/imports within the user's XSD directory, block remote HTTP/HTTPS fetches.
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "file");
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        this.schema = factory.newSchema(xsdPath.toFile());
    }

    /** Validates an XML file against the loaded schema and returns any {@link Rule#CDA_X001} findings. */
    public List<Finding> validate(Path xmlFile) throws IOException {
        var findings = new ArrayList<Finding>();
        Validator validator = schema.newValidator();
        try {
            validator.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            validator.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        } catch (SAXException ignored) {
            // Best-effort property hardening on validator instance.
        }
        try {
            validator.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        } catch (SAXException ignored) {
            // Not all JAXP Validator implementations expose Xerces features directly.
        }
        validator.setErrorHandler(new ErrorHandler() {
            @Override
            public void warning(SAXParseException e) {
                // XSD warnings are ignored; structural errors/fatals are recorded.
            }

            @Override
            public void error(SAXParseException e) {
                findings.add(new Finding(
                        Rule.CDA_X001,
                        "/",
                        Math.max(0, e.getLineNumber()),
                        "XSD validation error: " + clean(e.getMessage())));
            }

            @Override
            public void fatalError(SAXParseException e) {
                findings.add(new Finding(
                        Rule.CDA_X001,
                        "/",
                        Math.max(0, e.getLineNumber()),
                        "XSD fatal error: " + clean(e.getMessage())));
            }
        });
        try {
            validator.validate(new StreamSource(xmlFile.toFile()));
        } catch (SAXException e) {
            if (findings.isEmpty()) {
                findings.add(new Finding(Rule.CDA_X001, "/", 0, "XSD validation error: " + clean(e.getMessage())));
            }
        }
        return List.copyOf(findings);
    }

    private static String clean(String msg) {
        return msg == null ? "schema violation" : msg.replaceAll("\\s+", " ").trim();
    }
}
