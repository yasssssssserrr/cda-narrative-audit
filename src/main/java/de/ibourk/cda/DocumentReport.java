package de.ibourk.cda;

import java.util.List;
import java.util.Map;

/** Audit result for a single CDA document. */
public record DocumentReport(
        String file,
        String documentId,
        int score,
        Map<String, Long> countsByRule,
        Map<String, Long> countsBySeverity,
        List<Finding> findings) {

    public long errorCount() {
        return countsBySeverity.getOrDefault(Severity.ERROR.jsonName(), 0L);
    }

    public long warningCount() {
        return countsBySeverity.getOrDefault(Severity.WARNING.jsonName(), 0L);
    }

    public long infoCount() {
        return countsBySeverity.getOrDefault(Severity.INFO.jsonName(), 0L);
    }

    public boolean failsAt(Severity threshold) {
        return findings.stream().anyMatch(f -> f.severity().meetsOrExceeds(threshold));
    }
}
