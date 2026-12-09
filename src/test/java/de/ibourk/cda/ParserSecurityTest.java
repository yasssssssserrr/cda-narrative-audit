package de.ibourk.cda;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Security and robustness tests for {@link CdaXmlParser}: XXE, DTD bombs, size limits, and non-CDA input. */
class ParserSecurityTest {

    private final CdaXmlParser parser = new CdaXmlParser();

    @Test
    void rejectsXxeExternalEntityPayload(@TempDir Path tempDir) throws IOException {
        Path secret = tempDir.resolve("secret.txt");
        Files.writeString(secret, "TOP-SECRET-VALUE", StandardCharsets.UTF_8);

        String xxeXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE ClinicalDocument [
                  <!ENTITY xxe SYSTEM "%s">
                ]>
                <ClinicalDocument xmlns="urn:hl7-org:v3">
                  <title>&xxe;</title>
                </ClinicalDocument>
                """.formatted(secret.toUri());

        CdaParseException ex = assertThrows(CdaParseException.class,
                () -> parser.parse(new ByteArrayInputStream(xxeXml.getBytes(StandardCharsets.UTF_8))));
        assertTrue(ex.getMessage().toLowerCase().contains("dtd")
                || ex.getMessage().toLowerCase().contains("xml"), ex.getMessage());
        assertTrue(!ex.getMessage().contains("TOP-SECRET-VALUE"));
    }

    @Test
    void rejectsBillionLaughsDtdEntityExpansion() {
        String bomb = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE lolz [
                  <!ENTITY lol "lol">
                  <!ENTITY lol2 "&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;">
                  <!ENTITY lol3 "&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;">
                ]>
                <ClinicalDocument xmlns="urn:hl7-org:v3"><title>&lol3;</title></ClinicalDocument>
                """;

        CdaParseException ex = assertThrows(CdaParseException.class,
                () -> parser.parse(new ByteArrayInputStream(bomb.getBytes(StandardCharsets.UTF_8))));
        assertTrue(ex.getMessage().contains("DTD"), ex.getMessage());
    }

    @Test
    void rejectsHugeFileExceedingDefault10MiBLimit(@TempDir Path tempDir) throws IOException {
        Path huge = tempDir.resolve("huge.xml");
        byte[] chunk = " ".repeat(64 * 1024).getBytes(StandardCharsets.UTF_8);
        try (var out = Files.newOutputStream(huge)) {
            out.write("<ClinicalDocument xmlns=\"urn:hl7-org:v3\">".getBytes(StandardCharsets.UTF_8));
            // Write slightly over 10 MiB.
            for (int i = 0; i < 165; i++) {
                out.write(chunk);
            }
            out.write("</ClinicalDocument>".getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(Files.size(huge) > CdaXmlParser.DEFAULT_MAX_BYTES);

        CdaParseException ex = assertThrows(CdaParseException.class, () -> parser.parse(huge));
        assertTrue(ex.getMessage().contains("exceeds limit"), ex.getMessage());
    }

    @Test
    void rejectsStreamExceedingConfiguredSizeLimit() {
        var smallLimitParser = new CdaXmlParser(128);
        String payload = "<ClinicalDocument xmlns=\"urn:hl7-org:v3\"><title>"
                + "A".repeat(300) + "</title></ClinicalDocument>";

        CdaParseException ex = assertThrows(CdaParseException.class,
                () -> smallLimitParser.parse(new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8))));
        assertTrue(ex.getMessage().contains("size limit"), ex.getMessage());
    }

    @Test
    void rejectsNonCdaXmlAndMalformedInputs() {
        String html = "<html><body>not a cda</body></html>";
        CdaParseException htmlEx = assertThrows(CdaParseException.class,
                () -> parser.parse(new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8))));
        assertTrue(htmlEx.getMessage().contains("Not an HL7 CDA document"), htmlEx.getMessage());

        String wrongNs = "<ClinicalDocument xmlns=\"http://example.org/other\"/>";
        CdaParseException nsEx = assertThrows(CdaParseException.class,
                () -> parser.parse(new ByteArrayInputStream(wrongNs.getBytes(StandardCharsets.UTF_8))));
        assertTrue(nsEx.getMessage().contains("urn:hl7-org:v3"), nsEx.getMessage());

        String brokenXml = "<ClinicalDocument xmlns=\"urn:hl7-org:v3\"><unclosed>";
        assertThrows(CdaParseException.class,
                () -> parser.parse(new ByteArrayInputStream(brokenXml.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void allowsStandardXmlCharacterEntitiesInNarrative() throws Exception {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <ClinicalDocument xmlns="urn:hl7-org:v3">
                  <id root="1.2.3"/>
                  <component><structuredBody><component><section>
                    <text><content ID="n1">BP &lt; 120/80 &amp; stable</content></text>
                    <entry>
                      <observation classCode="OBS" moodCode="EVN">
                        <text><reference value="#n1"/></text>
                        <code code="55607006" codeSystem="2.16.840.1.113883.6.96" displayName="Problem"/>
                      </observation>
                    </entry>
                  </section></component></structuredBody></component>
                </ClinicalDocument>
                """;
        ParsedDocument doc = parser.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        DocumentReport report = CdaAuditor.audit("entities.xml", doc);
        assertEquals(100, report.score());
        assertEquals(0, report.findings().size());
    }
}
