package de.ibourk.cda;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Regression tests against CC0-1.0 public CDA corpus documents and synthetic baselines.
 * Expected findings are recorded in {@code docs/CORPUS.md}.
 */
class CorpusRegressionTest {

    private final CdaXmlParser parser = new CdaXmlParser();

    private DocumentReport auditFile(String relativePath) throws Exception {
        ParsedDocument doc = parser.parse(Path.of(relativePath));
        return CdaAuditor.audit(relativePath, doc);
    }

    @Test
    void hl7CcdaR21CcdExpectedFindings() throws Exception {
        DocumentReport report = auditFile("samples/corpus/hl7-ccda-r21-ccd.xml");
        assertEquals("2.16.840.1.113883.19.5.99999.1^TT988", report.documentId());
        assertEquals(8L, report.errorCount());
        assertEquals(13L, report.warningCount());
        assertEquals(68L, report.infoCount());
        assertEquals(Map.of(
                "CDA-N001", 8L,
                "CDA-N005", 28L,
                "CDA-N006", 40L,
                "CDA-N007", 13L), report.countsByRule());
        assertEquals(0, report.score());
    }

    @Test
    void hl7CcdaR21ConsultationNoteExpectedFindings() throws Exception {
        DocumentReport report = auditFile("samples/corpus/hl7-ccda-r21-consultation-note.xml");
        assertEquals("2.16.840.1.113883.19.5.99999.1^TT988", report.documentId());
        assertEquals(5L, report.errorCount());
        assertEquals(8L, report.warningCount());
        assertEquals(55L, report.infoCount());
        assertEquals(Map.of(
                "CDA-N001", 5L,
                "CDA-N005", 22L,
                "CDA-N006", 33L,
                "CDA-N007", 8L), report.countsByRule());
        assertEquals(0, report.score());
    }

    @Test
    void oncCuresSummaryOfCareHasZeroErrors() throws Exception {
        DocumentReport report = auditFile("samples/corpus/onc-cures-summary-of-care.xml");
        assertEquals("2.16.840.1.113883.19.5.99999.1^ds4p_2", report.documentId());
        assertEquals(0L, report.errorCount());
        assertEquals(23L, report.warningCount());
        assertEquals(57L, report.infoCount());
        assertEquals(Map.of(
                "CDA-N005", 24L,
                "CDA-N006", 33L,
                "CDA-N007", 23L), report.countsByRule());
        assertTrue(!report.failsAt(Severity.ERROR));
    }

    @Test
    void syntheticCleanAndElgaBaselinesPassWithScore100() throws Exception {
        DocumentReport clean = auditFile("samples/synthetic/clean-cda.xml");
        assertEquals(100, clean.score());
        assertTrue(clean.findings().isEmpty());

        DocumentReport elga = auditFile("samples/synthetic/elga-eimpfpass-synthetic.xml");
        assertEquals("1.2.40.0.34.99.9999^synthetic-elga-impf-001", elga.documentId());
        assertEquals(100, elga.score());
        assertTrue(elga.findings().isEmpty());

        DocumentReport broken = auditFile("samples/synthetic/broken-cda.xml");
        assertEquals(3L, broken.errorCount());
        assertEquals(2L, broken.warningCount());
        assertEquals(3L, broken.infoCount());
        assertEquals(45, broken.score());
    }
}
