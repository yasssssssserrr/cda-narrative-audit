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
        md.append("> This conversion is **lossy**. Only Patient, Condition (Problems), AllergyIntolerance (Allergies), ")
                .append("MedicationStatement (Medications), and Provenance are mapped.\n\n");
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
