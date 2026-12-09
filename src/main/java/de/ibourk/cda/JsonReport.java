package de.ibourk.cda;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Stable, documented JSON report format (schema version 1.0). */
public final class JsonReport {

    public static final String SCHEMA_VERSION = "1.0";
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private JsonReport() {
    }

    public static String render(List<DocumentReport> reports, Severity failOn) {
        long failedDocs = reports.stream().filter(r -> r.failsAt(failOn)).count();
        long totalErrors = reports.stream().mapToLong(DocumentReport::errorCount).sum();
        long totalWarnings = reports.stream().mapToLong(DocumentReport::warningCount).sum();
        long totalInfos = reports.stream().mapToLong(DocumentReport::infoCount).sum();

        var summary = new LinkedHashMap<String, Object>();
        summary.put("files", reports.size());
        summary.put("passed", reports.size() - failedDocs);
        summary.put("failed", failedDocs);
        summary.put("failOn", failOn.jsonName());
        summary.put("errors", totalErrors);
        summary.put("warnings", totalWarnings);
        summary.put("info", totalInfos);

        var docs = reports.stream().map(r -> documentNode(r, failOn)).toList();

        var tool = new LinkedHashMap<String, Object>();
        tool.put("name", Cli.TOOL_NAME);
        tool.put("version", Cli.TOOL_VERSION);

        var root = new LinkedHashMap<String, Object>();
        root.put("schemaVersion", SCHEMA_VERSION);
        root.put("tool", tool);
        root.put("summary", summary);
        root.put("documents", docs);

        try {
            return MAPPER.writeValueAsString(root) + "\n";
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Map<String, Object> documentNode(DocumentReport report, Severity failOn) {
        var node = new LinkedHashMap<String, Object>();
        node.put("file", report.file());
        node.put("documentId", report.documentId());
        node.put("passed", !report.failsAt(failOn));
        node.put("score", report.score());
        node.put("countsBySeverity", report.countsBySeverity());
        node.put("countsByRule", report.countsByRule());
        node.put("findings", report.findings().stream().map(JsonReport::findingNode).toList());
        return node;
    }

    private static Map<String, Object> findingNode(Finding f) {
        var node = new LinkedHashMap<String, Object>();
        node.put("ruleId", f.ruleId());
        node.put("severity", f.severity().jsonName());
        node.put("xpath", f.xpath());
        node.put("line", f.line() > 0 ? f.line() : null);
        node.put("message", f.message());
        node.put("docUrl", f.docUrl());
        return node;
    }
}
