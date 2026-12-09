package de.ibourk.cda.map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import de.ibourk.cda.Cli;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Explicit loss ledger for a CDA-to-FHIR conversion.
 * Lists every CDA element that was mapped and every section, entry, or field that was dropped and why.
 */
public record LossReport(
        String sourceFile,
        String documentId,
        String targetDocumentType,
        Map<String, Integer> resourcesGenerated,
        List<MappedItem> mapped,
        List<UnmappedItem> unmapped) {

    public static final String SCHEMA_VERSION = "1.0";
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    public record MappedItem(String cdaXpath, String cdaElement, String fhirResourceType, String fhirFullUrl) {
    }

    public record UnmappedItem(String cdaXpath, String cdaElement, String reason) {
    }

    public String toJson() {
        var tool = new LinkedHashMap<String, Object>();
        tool.put("name", Cli.TOOL_NAME);
        tool.put("version", Cli.TOOL_VERSION);

        var summary = new LinkedHashMap<String, Object>();
        summary.put("lossless", false);
        summary.put("mappedCount", mapped.size());
        summary.put("unmappedCount", unmapped.size());
        summary.put("resourcesGenerated", resourcesGenerated);

        var root = new LinkedHashMap<String, Object>();
        root.put("schemaVersion", SCHEMA_VERSION);
        root.put("tool", tool);
        root.put("sourceFile", sourceFile);
        root.put("documentId", documentId);
        root.put("targetDocumentType", targetDocumentType);
        root.put("summary", summary);
        root.put("mapped", mapped);
        root.put("unmapped", unmapped);

        try {
            return MAPPER.writeValueAsString(root) + "\n";
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    public String toMarkdown() {
        var md = new StringBuilder("## CDA to FHIR R4 Mapping Loss Report\n\n");
        md.append("> This conversion is **lossy**. Mapped resources: `Patient`, `Condition` (Problems), `AllergyIntolerance` (Allergies), ")
                .append("`MedicationStatement` (Medications), `Immunization` (Immunizations), `Observation` (Vital Signs, Results, Social History), ")
                .append("`Procedure` (Procedures), `Encounter` (Encounters), `FamilyMemberHistory` (Family History), `CarePlan` (Plan of Treatment), and `Provenance`.\n\n");
        md.append("- **Source:** `").append(escape(sourceFile)).append("`\n");
        md.append("- **Document ID:** `").append(escape(documentId)).append("`\n");
        md.append("- **Mapped items:** ").append(mapped.size()).append('\n');
        md.append("- **Unmapped / dropped items:** ").append(unmapped.size()).append("\n\n");

        md.append("### Resources generated\n\n");
        md.append("| Resource type | Count |\n|---|---:|\n");
        resourcesGenerated.forEach((k, v) -> md.append("| `%s` | %d |%n".formatted(k, v)));

        md.append("\n### Mapped elements\n\n");
        md.append("| CDA Element | CDA XPath | FHIR Resource | Target `fullUrl` |\n|---|---|---|---|\n");
        for (MappedItem m : mapped) {
            md.append("| %s | `%s` | `%s` | `%s` |%n".formatted(
                    escape(m.cdaElement()), escape(m.cdaXpath()), m.fhirResourceType(), m.fhirFullUrl()));
        }

        md.append("\n### Unmapped / dropped elements\n\n");
        md.append("| CDA Element | CDA XPath | Reason |\n|---|---|---|\n");
        for (UnmappedItem u : unmapped) {
            md.append("| %s | `%s` | %s |%n".formatted(
                    escape(u.cdaElement()), escape(u.cdaXpath()), escape(u.reason())));
        }
        return md.toString();
    }

    public String toHtml() {
        int total = Math.max(1, mapped.size() + unmapped.size());
        int pct = (int) Math.round(100.0 * mapped.size() / total);
        var html = new StringBuilder();
        html.append("""
                <!doctype html>
                <html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                <title>CDA to FHIR R4 Mapping Loss Report</title>
                <style>
                body{margin:0;padding:24px;font:14px/1.5 -apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;background:#f8fafc;color:#0f172a}
                main{max-width:1120px;margin:0 auto}h1{margin:0 0 6px;font-size:22px}.warn-box{background:#fffbeb;border:1px solid #f59e0b;padding:10px 14px;border-radius:8px;margin:12px 0 18px}
                .bar{height:12px;background:#fee2e2;border-radius:99px;overflow:hidden;margin:8px 0 18px}.bar>div{height:100%;background:#16a34a}
                .card{background:#fff;border:1px solid #e2e8f0;border-radius:10px;margin-bottom:16px;overflow:hidden}
                .card h2{margin:0;padding:10px 14px;font-size:15px;background:#f1f5f9;border-bottom:1px solid #e2e8f0}
                table{width:100%;border-collapse:collapse;font-size:13px}th,td{padding:8px 12px;text-align:left;border-bottom:1px solid #e2e8f0;vertical-align:top}
                th{font-size:11px;text-transform:uppercase;color:#475569;background:#fafafa}code{font-family:ui-monospace,Consolas,monospace;font-size:12px;word-break:break-all}
                </style></head><body><main>
                <h1>CDA to FHIR R4 Mapping Loss Report</h1>
                <div class="warn-box"><strong>Lossy conversion notice:</strong> Source <code>""");
        html.append(escapeHtml(sourceFile)).append("</code> (Document ID <code>").append(escapeHtml(documentId))
                .append("</code>) &mdash; <strong>").append(mapped.size()).append("</strong> mapped, <strong>")
                .append(unmapped.size()).append("</strong> unmapped/dropped (").append(pct).append("% mapped).</div>");
        html.append("<div class=\"bar\"><div style=\"width:").append(pct).append("%\"></div></div>");

        html.append("<div class=\"card\"><h2>Resources Generated</h2><table><thead><tr><th>Resource Type</th><th>Count</th></tr></thead><tbody>");
        resourcesGenerated.forEach((k, v) -> html.append("<tr><td><code>").append(escapeHtml(k))
                .append("</code></td><td>").append(v).append("</td></tr>"));
        html.append("</tbody></table></div>");

        html.append("<div class=\"card\"><h2>Mapped Elements (").append(mapped.size())
                .append(")</h2><table><thead><tr><th>CDA Element</th><th>CDA XPath</th><th>FHIR Resource</th><th>fullUrl</th></tr></thead><tbody>");
        for (MappedItem m : mapped) {
            html.append("<tr><td>").append(escapeHtml(m.cdaElement()))
                    .append("</td><td><code>").append(escapeHtml(m.cdaXpath()))
                    .append("</code></td><td><code>").append(escapeHtml(m.fhirResourceType()))
                    .append("</code></td><td><code>").append(escapeHtml(m.fhirFullUrl())).append("</code></td></tr>");
        }
        html.append("</tbody></table></div>");

        html.append("<div class=\"card\"><h2>Unmapped / Dropped Elements (").append(unmapped.size())
                .append(")</h2><table><thead><tr><th>CDA Element</th><th>CDA XPath</th><th>Reason</th></tr></thead><tbody>");
        for (UnmappedItem u : unmapped) {
            html.append("<tr><td>").append(escapeHtml(u.cdaElement()))
                    .append("</td><td><code>").append(escapeHtml(u.cdaXpath()))
                    .append("</code></td><td>").append(escapeHtml(u.reason())).append("</td></tr>");
        }
        html.append("</tbody></table></div></main></body></html>\n");
        return html.toString();
    }

    private static String escapeHtml(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private static String escape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("|", "\\|")
                .replaceAll("\\s+", " ");
    }
}
