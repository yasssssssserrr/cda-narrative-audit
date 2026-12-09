package de.ibourk.cda;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests CLI exit codes, folder fault isolation, JSON/Markdown formatting, and official SARIF 2.1.0 schema compliance. */
class CliAndFormattersTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private record RunResult(int code, String stdout, String stderr) {
    }

    private static RunResult runCli(String... args) {
        var outBytes = new ByteArrayOutputStream();
        var errBytes = new ByteArrayOutputStream();
        int code = Cli.run(args,
                new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));
        return new RunResult(code, outBytes.toString(StandardCharsets.UTF_8), errBytes.toString(StandardCharsets.UTF_8));
    }

    @Test
    void cleanFileExitsZeroAndWritesValidReports(@TempDir Path tempDir) throws Exception {
        Path json = tempDir.resolve("report.json");
        Path sarif = tempDir.resolve("report.sarif");
        Path md = tempDir.resolve("report.md");
        Path html = tempDir.resolve("report.html");

        RunResult res = runCli("audit", "samples/synthetic/clean-cda.xml",
                "--json", json.toString(),
                "--sarif", sarif.toString(),
                "--markdown", md.toString(),
                "--html", html.toString());

        assertEquals(Cli.EXIT_CLEAN, res.code(), res.stderr());
        assertTrue(res.stdout().contains("PASS"));
        assertTrue(res.stdout().contains("score 100/100"));

        JsonNode jsonNode = MAPPER.readTree(Files.readString(json));
        assertEquals("1.0", jsonNode.get("schemaVersion").asText());
        assertEquals(1, jsonNode.get("summary").get("passed").asInt());
        assertEquals(0, jsonNode.get("summary").get("failed").asInt());

        assertValidSarif(Files.readString(sarif));
        assertTrue(Files.readString(md).contains("## CDA narrative audit"));
        assertTrue(Files.readString(html).contains("CDA Narrative Audit Report"));
    }

    @Test
    void failOnErrorVsWarningExitCodes(@TempDir Path tempDir) throws Exception {
        Path warningOnly = tempDir.resolve("warning-only.xml");
        Files.writeString(warningOnly, """
                <?xml version="1.0" encoding="UTF-8"?>
                <ClinicalDocument xmlns="urn:hl7-org:v3">
                  <id root="1.2.3"/>
                  <component><structuredBody><component><section>
                    <text><content ID="p1">Fever</content></text>
                    <entry>
                      <observation classCode="OBS" moodCode="EVN">
                        <text><reference value="#p1"/></text>
                        <code code="386661006" codeSystem="2.16.840.1.113883.6.96"/>
                      </observation>
                    </entry>
                  </section></component></structuredBody></component>
                </ClinicalDocument>
                """, StandardCharsets.UTF_8);

        RunResult defaultFailOn = runCli("audit", warningOnly.toString());
        assertEquals(Cli.EXIT_CLEAN, defaultFailOn.code());

        RunResult failOnWarning = runCli("audit", warningOnly.toString(), "--fail-on", "warning");
        assertEquals(Cli.EXIT_FINDINGS, failOnWarning.code());
        assertTrue(failOnWarning.stdout().contains("CDA-N007"));
    }

    @Test
    void folderRunContinuesPastBadFilesAndSarifPassesOfficialSchema(@TempDir Path tempDir) throws Exception {
        Path inputDir = tempDir.resolve("batch");
        Files.createDirectories(inputDir);
        Files.copy(Path.of("samples/synthetic/clean-cda.xml"), inputDir.resolve("01-clean.xml"));
        Files.copy(Path.of("samples/synthetic/broken-cda.xml"), inputDir.resolve("02-broken.xml"));
        Files.writeString(inputDir.resolve("03-xxe.xml"),
                "<!DOCTYPE x [<!ENTITY a 'b'>]><ClinicalDocument xmlns='urn:hl7-org:v3'/>", StandardCharsets.UTF_8);
        Files.writeString(inputDir.resolve("04-not-cda.xml"),
                "<Patient xmlns=\"http://hl7.org/fhir\"/>", StandardCharsets.UTF_8);
        Files.writeString(inputDir.resolve("ignore.txt"), "ignored", StandardCharsets.UTF_8);

        Path json = tempDir.resolve("out/report.json");
        Path sarif = tempDir.resolve("out/report.sarif");
        Path md = tempDir.resolve("out/report.md");

        RunResult res = runCli("audit", inputDir.toString(),
                "--json", json.toString(),
                "--sarif", sarif.toString(),
                "--markdown", md.toString());

        assertEquals(Cli.EXIT_FINDINGS, res.code());
        assertTrue(res.stdout().contains("4 file(s), 1 passed, 3 failed"));

        JsonNode jsonNode = MAPPER.readTree(Files.readString(json));
        assertEquals(4, jsonNode.get("documents").size());
        assertEquals(100, jsonNode.get("documents").get(0).get("score").asInt());
        assertEquals(0, jsonNode.get("documents").get(2).get("score").asInt());
        assertEquals("CDA-P001", jsonNode.get("documents").get(2).get("findings").get(0).get("ruleId").asText());
        assertEquals("CDA-P001", jsonNode.get("documents").get(3).get("findings").get(0).get("ruleId").asText());

        String sarifText = Files.readString(sarif);
        assertValidSarif(sarifText);
        JsonNode sarifNode = MAPPER.readTree(sarifText);
        assertTrue(sarifNode.get("runs").get(0).get("results").size() >= 6);

        String mdText = Files.readString(md);
        assertTrue(mdText.contains("CDA-N001"));
        assertTrue(mdText.contains("CDA-P001"));
        assertTrue(mdText.contains("docs/RULES.md#cda-n001"));
    }

    @Test
    void markdownEscapesHtmlFromUntrustedXml(@TempDir Path tempDir) throws Exception {
        Path tricky = tempDir.resolve("tricky.xml");
        Files.writeString(tricky, """
                <?xml version="1.0" encoding="UTF-8"?>
                <ClinicalDocument xmlns="urn:hl7-org:v3">
                  <id root="1.2.3"/>
                  <component><structuredBody><component><section>
                    <text><paragraph>x</paragraph></text>
                    <entry>
                      <observation classCode="OBS" moodCode="EVN">
                        <text><reference value="#&lt;script&gt;alert(1)&lt;/script&gt;"/></text>
                        <code code="1" codeSystem="2" displayName="x"/>
                      </observation>
                    </entry>
                  </section></component></structuredBody></component>
                </ClinicalDocument>
                """, StandardCharsets.UTF_8);

        Path md = tempDir.resolve("out.md");
        Path html = tempDir.resolve("out.html");
        RunResult res = runCli("audit", tricky.toString(), "--markdown", md.toString(), "--html", html.toString());
        assertEquals(Cli.EXIT_FINDINGS, res.code());
        String content = Files.readString(md);
        assertTrue(!content.contains("<script>"));
        assertTrue(content.contains("&lt;script&gt;"));
        String htmlContent = Files.readString(html);
        assertTrue(!htmlContent.contains("<script>alert(1)</script>"));
        assertTrue(htmlContent.contains("&lt;script&gt;alert(1)&lt;/script&gt;"));
    }

    @Test
    void streamsLarge5MbDocumentWith5000EntriesQuickly(@TempDir Path tempDir) throws Exception {
        Path large = tempDir.resolve("large-5000.xml");
        try (var w = Files.newBufferedWriter(large, StandardCharsets.UTF_8)) {
            w.write("""
                    <?xml version="1.0" encoding="UTF-8"?>
                    <ClinicalDocument xmlns="urn:hl7-org:v3">
                      <id root="2.16.840.1.113883.19.5" extension="scale-5000"/>
                      <component><structuredBody><component><section>
                        <code code="11450-4" codeSystem="2.16.840.1.113883.6.1" displayName="Problem list"/>
                        <text><list>
                    """);
            for (int i = 0; i < 5000; i++) {
                w.write("<item><content ID=\"p" + i + "\">Asthma item " + i + " padding-text-for-realistic-size</content></item>\n");
            }
            w.write("</list></text>\n");
            for (int i = 0; i < 5000; i++) {
                w.write("<entry><observation classCode=\"OBS\" moodCode=\"EVN\">"
                        + "<code code=\"195967001\" codeSystem=\"2.16.840.1.113883.6.96\" displayName=\"Asthma\">"
                        + "<originalText><reference value=\"#p" + i + "\"/></originalText></code>"
                        + "</observation></entry>\n");
            }
            w.write("</section></component></structuredBody></component></ClinicalDocument>\n");
        }
        assertTrue(Files.size(large) > 1_500_000L, "Expected multi-megabyte test document");

        long startMs = System.currentTimeMillis();
        RunResult res = runCli("audit", large.toString());
        long elapsedMs = System.currentTimeMillis() - startMs;

        assertEquals(Cli.EXIT_CLEAN, res.code(), res.stderr());
        assertTrue(res.stdout().contains("score 100/100"));
        assertTrue(elapsedMs < 5000, "Streaming audit took too long: " + elapsedMs + " ms");
    }

    @Test
    void usageAndIoErrorsExitTwo(@TempDir Path tempDir) throws Exception {
        assertEquals(Cli.EXIT_USAGE_OR_IO, runCli().code());
        assertEquals(Cli.EXIT_USAGE_OR_IO, runCli("bogus").code());
        assertEquals(Cli.EXIT_USAGE_OR_IO, runCli("audit").code());
        assertEquals(Cli.EXIT_USAGE_OR_IO, runCli("audit", "--unknown").code());
        assertEquals(Cli.EXIT_USAGE_OR_IO, runCli("audit", "--json").code());
        assertEquals(Cli.EXIT_USAGE_OR_IO, runCli("audit", "--sarif").code());
        assertEquals(Cli.EXIT_USAGE_OR_IO, runCli("audit", "--markdown").code());
        assertEquals(Cli.EXIT_USAGE_OR_IO, runCli("audit", "--fail-on", "info", "samples/synthetic/clean-cda.xml").code());
        assertEquals(Cli.EXIT_USAGE_OR_IO, runCli("audit", tempDir.resolve("nope.xml").toString()).code());

        Path emptyDir = tempDir.resolve("empty");
        Files.createDirectories(emptyDir);
        assertEquals(Cli.EXIT_USAGE_OR_IO, runCli("audit", emptyDir.toString()).code());

        // Writing --json onto an existing directory triggers exit 2.
        assertEquals(Cli.EXIT_USAGE_OR_IO,
                runCli("audit", "samples/synthetic/clean-cda.xml", "--json", emptyDir.toString()).code());

        assertEquals(Cli.EXIT_CLEAN, runCli("--help").code());
        assertEquals(Cli.EXIT_CLEAN, runCli("--version").code());
        assertEquals(Cli.EXIT_CLEAN, runCli("audit", "--help").code());
    }

    private static void assertValidSarif(String sarifJson) throws Exception {
        try (InputStream schemaStream = CliAndFormattersTest.class.getResourceAsStream("/sarif-schema-2.1.0.json")) {
            assertTrue(schemaStream != null, "Missing /sarif-schema-2.1.0.json test resource");
            JsonSchemaFactory factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V4);
            JsonSchema schema = factory.getSchema(schemaStream);
            JsonNode instance = MAPPER.readTree(sarifJson);
            Set<ValidationMessage> errors = schema.validate(instance);
            assertEquals(Set.of(), errors, "SARIF 2.1.0 schema violations: " + errors);
        }
    }
}
