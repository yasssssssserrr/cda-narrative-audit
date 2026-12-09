package de.ibourk.cda;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests opt-in XSD validation ({@code --xsd}), local and remote FHIR terminology validation
 * ({@code --terminology}, {@code --tx-server}), and cross-section narrative reference detection ({@code CDA-N010}).
 */
class TerminologyAndXsdTest {

    private final CdaXmlParser parser = new CdaXmlParser();

    @Test
    void n010_crossSectionReference_triggersWarningAndPassesSameSection() throws Exception {
        String crossSectionXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <ClinicalDocument xmlns="urn:hl7-org:v3">
                  <id root="2.16.840.1.113883.19.5" extension="cross-1"/>
                  <component><structuredBody>
                    <component><section>
                      <code code="11450-4" codeSystem="2.16.840.1.113883.6.1" displayName="Problem list"/>
                      <text><content ID="prob1">Asthma</content></text>
                    </section></component>
                    <component><section>
                      <code code="10160-0" codeSystem="2.16.840.1.113883.6.1" displayName="Medications"/>
                      <text><paragraph>Amlodipine</paragraph></text>
                      <entry>
                        <substanceAdministration classCode="SBADM" moodCode="EVN">
                          <text><reference value="#prob1"/></text>
                          <consumable><manufacturedProduct><manufacturedMaterial>
                            <code code="197361" codeSystem="2.16.840.1.113883.6.88" displayName="Amlodipine 5 MG"/>
                          </manufacturedMaterial></manufacturedProduct></consumable>
                        </substanceAdministration>
                      </entry>
                    </section></component>
                  </structuredBody></component>
                </ClinicalDocument>
                """;
        ParsedDocument doc = parser.parse(new ByteArrayInputStream(crossSectionXml.getBytes(StandardCharsets.UTF_8)));
        DocumentReport report = CdaAuditor.audit("cross.xml", doc);
        assertEquals(1L, report.countsByRule().get("CDA-N010"));
        assertEquals(95, report.score());
    }

    @Test
    void localTerminologyFileChecksExistenceDisplayAndUnavailableSystems(@TempDir Path tempDir) throws Exception {
        Path termFile = tempDir.resolve("terms.json");
        Files.writeString(termFile, """
                {
                  "2.16.840.1.113883.6.1": {
                    "11450-4": "Problem list"
                  },
                  "2.16.840.1.113883.6.96": {
                    "195967001": "Asthma"
                  }
                }
                """, StandardCharsets.UTF_8);

        Path cda = tempDir.resolve("doc.xml");
        Files.writeString(cda, """
                <?xml version="1.0" encoding="UTF-8"?>
                <ClinicalDocument xmlns="urn:hl7-org:v3">
                  <id root="1.2.3"/>
                  <component><structuredBody><component><section>
                    <code code="11450-4" codeSystem="2.16.840.1.113883.6.1" displayName="Wrong Display"/>
                    <text><content ID="p1">Asthma</content></text>
                    <entry>
                      <observation classCode="OBS" moodCode="EVN">
                        <text><reference value="#p1"/></text>
                        <code code="55607006" codeSystem="2.16.840.1.113883.6.96" displayName="Problem"/>
                        <value code="197361" codeSystem="2.16.840.1.113883.6.88" displayName="Amlodipine"/>
                      </observation>
                    </entry>
                  </section></component></structuredBody></component>
                </ClinicalDocument>
                """, StandardCharsets.UTF_8);

        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        int code = Cli.run(
                new String[] {"audit", cda.toString(), "--terminology", termFile.toString()},
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));

        // 55607006 is missing from local SNOMED map -> CDA-T002 error (exit 1).
        assertEquals(Cli.EXIT_FINDINGS, code, err.toString(StandardCharsets.UTF_8));
        assertTrue(out.toString(StandardCharsets.UTF_8).contains("CDA-T002"));

        TerminologyChecker checker = TerminologyChecker.fromJsonFile(termFile);
        DocumentReport report = CdaAuditor.audit("doc.xml", parser.parse(cda), checker, java.util.List.of());
        assertEquals(1L, report.countsByRule().get("CDA-T002"));
        assertEquals(1L, report.countsByRule().get("CDA-T003"));
        assertEquals(1L, report.countsByRule().get("CDA-T004"));
    }

    @Test
    void remoteFhirTxServerValidatesCodesAndReportsUnavailable(@TempDir Path tempDir) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/CodeSystem/$validate-code", exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            String body;
            if (query != null && query.contains("code=11450-4")) {
                body = """
                        {"resourceType":"Parameters","parameter":[
                          {"name":"result","valueBoolean":true},
                          {"name":"display","valueString":"Problem list - Reported"}
                        ]}""";
            } else if (query != null && query.contains("code=9999999")) {
                body = """
                        {"resourceType":"Parameters","parameter":[
                          {"name":"result","valueBoolean":false},
                          {"name":"message","valueString":"Code 9999999 not found in SNOMED CT"}
                        ]}""";
            } else if (query != null && query.contains("code=34133-9")) {
                body = """
                        {"resourceType":"Parameters","parameter":[
                          {"name":"result","valueBoolean":false},
                          {"name":"display","valueString":"Summary of Episode Note"},
                          {"name":"message","valueString":"Wrong Display Name 'Summarization of Episode Note'"}
                        ]}""";
            } else {
                body = """
                        {"resourceType":"Parameters","parameter":[
                          {"name":"result","valueBoolean":false},
                          {"name":"message","valueString":"A definition for CodeSystem 'urn:oid:1.2.3.4.5' could not be found, so the code cannot be validated"}
                        ]}""";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/fhir+json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            TerminologyChecker checker = TerminologyChecker.fromFhirTxServer(baseUrl);

            // Valid code, different display -> DISPLAY_MISMATCH
            var r1 = checker.check(CodeSyntax.OID_LOINC, "11450-4", "Problem list");
            assertEquals(TerminologyChecker.Status.DISPLAY_MISMATCH, r1.status());

            // Valid code, matching display -> VALID
            var r2 = checker.check(CodeSyntax.OID_LOINC, "11450-4", "Problem list - Reported");
            assertEquals(TerminologyChecker.Status.VALID, r2.status());

            // Valid code, different display with tx.fhir.org-style result=false -> DISPLAY_MISMATCH
            var r1b = checker.check(CodeSyntax.OID_LOINC, "34133-9", "Summarization of Episode Note");
            assertEquals(TerminologyChecker.Status.DISPLAY_MISMATCH, r1b.status());
            assertEquals("Summary of Episode Note", r1b.detail());

            // Rejected code -> UNKNOWN_CODE
            var r3 = checker.check(CodeSyntax.OID_SNOMED, "9999999", "Fake");
            assertEquals(TerminologyChecker.Status.UNKNOWN_CODE, r3.status());

            // Unknown system -> UNAVAILABLE (explicitly reported, never silently valid)
            var r4 = checker.check("1.2.3.4.5", "XYZ", "Other");
            assertEquals(TerminologyChecker.Status.UNAVAILABLE, r4.status());

            // End-to-end CLI with --tx-server
            var out = new ByteArrayOutputStream();
            int exit = Cli.run(
                    new String[] {"audit", "samples/synthetic/clean-cda.xml", "--tx-server", baseUrl},
                    new PrintStream(out, true, StandardCharsets.UTF_8),
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            assertEquals(Cli.EXIT_CLEAN, exit);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void xsdValidationAcceptsValidAndFlagsStructuralViolations(@TempDir Path tempDir) throws Exception {
        Path xsd = tempDir.resolve("mini-cda.xsd");
        Files.writeString(xsd, """
                <?xml version="1.0" encoding="UTF-8"?>
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"
                           targetNamespace="urn:hl7-org:v3"
                           xmlns="urn:hl7-org:v3"
                           elementFormDefault="qualified">
                  <xs:element name="ClinicalDocument">
                    <xs:complexType>
                      <xs:sequence>
                        <xs:element name="id">
                          <xs:complexType>
                            <xs:attribute name="root" type="xs:string" use="required"/>
                          </xs:complexType>
                        </xs:element>
                        <xs:element name="title" type="xs:string"/>
                      </xs:sequence>
                    </xs:complexType>
                  </xs:element>
                </xs:schema>
                """, StandardCharsets.UTF_8);

        Path validDoc = tempDir.resolve("valid.xml");
        Files.writeString(validDoc, """
                <?xml version="1.0" encoding="UTF-8"?>
                <ClinicalDocument xmlns="urn:hl7-org:v3">
                  <id root="1.2.3"/>
                  <title>Valid</title>
                </ClinicalDocument>
                """, StandardCharsets.UTF_8);

        Path invalidDoc = tempDir.resolve("invalid.xml");
        Files.writeString(invalidDoc, """
                <?xml version="1.0" encoding="UTF-8"?>
                <ClinicalDocument xmlns="urn:hl7-org:v3">
                  <id root="1.2.3"/>
                  <unexpectedElement/>
                </ClinicalDocument>
                """, StandardCharsets.UTF_8);

        var out1 = new ByteArrayOutputStream();
        assertEquals(Cli.EXIT_CLEAN, Cli.run(
                new String[] {"audit", validDoc.toString(), "--xsd", xsd.toString()},
                new PrintStream(out1, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)));

        var out2 = new ByteArrayOutputStream();
        assertEquals(Cli.EXIT_FINDINGS, Cli.run(
                new String[] {"audit", invalidDoc.toString(), "--xsd", xsd.toString()},
                new PrintStream(out2, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)));
        assertTrue(out2.toString(StandardCharsets.UTF_8).contains("CDA-X001"));

        // Missing XSD file exits 2.
        assertEquals(Cli.EXIT_USAGE_OR_IO, Cli.run(
                new String[] {"audit", validDoc.toString(), "--xsd", tempDir.resolve("nope.xsd").toString()},
                new PrintStream(new ByteArrayOutputStream()),
                new PrintStream(new ByteArrayOutputStream())));
    }

    @Test
    void schematronValidationDistinguishesErrorsAndWarnings(@TempDir Path tempDir) throws Exception {
        // Synthetic clean sample satisfies all CORE rules in samples/schematron/cda-r2-core.sch
        var outClean = new ByteArrayOutputStream();
        assertEquals(Cli.EXIT_CLEAN, Cli.run(
                new String[] {
                        "audit", "samples/synthetic/clean-cda.xml",
                        "--schematron", "samples/schematron/cda-r2-core.sch"
                },
                new PrintStream(outClean, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)));

        // Missing confidentialityCode and recordTarget -> CDA-S001 errors; missing section/title -> CDA-S002 warning
        Path badDoc = tempDir.resolve("missing-header.xml");
        Files.writeString(badDoc, """
                <?xml version="1.0" encoding="UTF-8"?>
                <ClinicalDocument xmlns="urn:hl7-org:v3">
                  <id root="1.2.3"/>
                  <code code="34133-9" codeSystem="2.16.840.1.113883.6.1" displayName="CCD"/>
                  <effectiveTime value="20261209"/>
                  <component><structuredBody><component><section>
                    <text><paragraph>Empty</paragraph></text>
                  </section></component></structuredBody></component>
                </ClinicalDocument>
                """, StandardCharsets.UTF_8);

        var outBad = new ByteArrayOutputStream();
        assertEquals(Cli.EXIT_FINDINGS, Cli.run(
                new String[] {
                        "audit", badDoc.toString(),
                        "--schematron", "samples/schematron/cda-r2-core.sch"
                },
                new PrintStream(outBad, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)));
        String text = outBad.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("CDA-S001"));
        assertTrue(text.contains("CORE-04"));
        assertTrue(text.contains("CORE-05"));

        DocumentReport rep = CdaAuditor.audit(
                "bad.xml",
                parser.parse(badDoc),
                null,
                new SchematronValidator(Path.of("samples/schematron/cda-r2-core.sch")).validate(badDoc));
        assertEquals(2L, rep.countsByRule().get("CDA-S001"));
        assertEquals(1L, rep.countsByRule().get("CDA-S002"));
    }
}
