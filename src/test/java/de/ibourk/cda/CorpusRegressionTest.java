package de.ibourk.cda;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Regression tests against six verified CC0-1.0 public CDA corpus documents and synthetic baselines.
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
        assertEquals(15L, report.warningCount());
        assertEquals(68L, report.infoCount());
        assertEquals(Map.of(
                "CDA-N001", 8L,
                "CDA-N005", 28L,
                "CDA-N006", 40L,
                "CDA-N007", 13L,
                "CDA-N009", 1L,
                "CDA-N010", 1L), report.countsByRule());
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
    void hl7CcdaR21DischargeSummaryAndProgressNoteExpectedFindings() throws Exception {
        DocumentReport discharge = auditFile("samples/corpus/hl7-ccda-r21-discharge-summary.xml");
        assertEquals(0L, discharge.errorCount());
        assertEquals(Map.of(
                "CDA-N002", 1L,
                "CDA-N005", 4L,
                "CDA-N006", 6L,
                "CDA-N007", 17L,
                "CDA-T001", 2L), discharge.countsByRule());

        DocumentReport progress = auditFile("samples/corpus/hl7-ccda-r21-progress-note.xml");
        assertEquals(5L, progress.errorCount());
        assertEquals(Map.of(
                "CDA-N001", 5L,
                "CDA-N005", 22L,
                "CDA-N006", 23L,
                "CDA-N007", 7L), progress.countsByRule());
    }

    @Test
    void oncCuresSamplesHaveZeroErrors() throws Exception {
        DocumentReport toc = auditFile("samples/corpus/onc-cures-summary-of-care.xml");
        assertEquals("2.16.840.1.113883.19.5.99999.1^ds4p_2", toc.documentId());
        assertEquals(0L, toc.errorCount());
        assertEquals(26L, toc.warningCount());
        assertEquals(57L, toc.infoCount());
        assertEquals(Map.of(
                "CDA-N005", 24L,
                "CDA-N006", 33L,
                "CDA-N007", 23L,
                "CDA-N009", 1L,
                "CDA-T001", 2L), toc.countsByRule());
        assertTrue(!toc.failsAt(Severity.ERROR));

        DocumentReport referral = auditFile("samples/corpus/onc-cures-referral-note.xml");
        assertEquals(0L, referral.errorCount());
        assertEquals(Map.of(
                "CDA-N005", 4L,
                "CDA-N006", 9L,
                "CDA-N007", 9L), referral.countsByRule());
        assertTrue(!referral.failsAt(Severity.ERROR));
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
