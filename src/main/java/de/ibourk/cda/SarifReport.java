package de.ibourk.cda;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Renders audit reports as SARIF 2.1.0 for GitHub Code Scanning and CI tooling. */
public final class SarifReport {

    public static final String SCHEMA = "https://json.schemastore.org/sarif-2.1.0.json";
    public static final String REPO_URL = "https://github.com/yasssssssserrr/cda-narrative-audit";

    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private SarifReport() {
    }

    public static String render(List<DocumentReport> reports) {
        var usedRules = new TreeSet<>(Comparator.comparing(Rule::id));
        var results = new ArrayList<Map<String, Object>>();

        for (DocumentReport report : reports) {
            String uri = uriOf(report.file());
            for (Finding f : report.findings()) {
                usedRules.add(f.rule());
                results.add(resultNode(f, uri));
            }
        }

        var driver = new LinkedHashMap<String, Object>();
        driver.put("name", Cli.TOOL_NAME);
        driver.put("version", Cli.TOOL_VERSION);
        driver.put("informationUri", REPO_URL);
        driver.put("rules", usedRules.stream().map(SarifReport::ruleDescriptor).toList());

        var run = new LinkedHashMap<String, Object>();
        run.put("tool", Map.of("driver", driver));
        run.put("results", results);

        var sarif = new LinkedHashMap<String, Object>();
        sarif.put("$schema", SCHEMA);
        sarif.put("version", "2.1.0");
        sarif.put("runs", List.of(run));

        try {
            return MAPPER.writeValueAsString(sarif) + "\n";
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Map<String, Object> ruleDescriptor(Rule rule) {
        var descriptor = new LinkedHashMap<String, Object>();
        descriptor.put("id", rule.id());
        descriptor.put("name", rule.ruleName());
        descriptor.put("shortDescription", Map.of("text", rule.description()));
        descriptor.put("helpUri", rule.docUrl());
        descriptor.put("defaultConfiguration", Map.of("level", rule.severity().sarifLevel()));
        return descriptor;
    }

    private static Map<String, Object> resultNode(Finding f, String uri) {
        var physicalLocation = new LinkedHashMap<String, Object>();
        physicalLocation.put("artifactLocation", Map.of("uri", uri));
        if (f.line() >= 1) {
            physicalLocation.put("region", Map.of("startLine", f.line()));
        }

        var result = new LinkedHashMap<String, Object>();
        result.put("ruleId", f.ruleId());
        result.put("level", f.severity().sarifLevel());
        result.put("message", Map.of("text", f.message() + " (" + f.xpath() + ")"));
        result.put("locations", List.of(Map.of("physicalLocation", physicalLocation)));
        result.put("properties", Map.of("xpath", f.xpath()));
        return result;
    }

    /** Produces a clean URI reference: relative forward-slash path when under CWD, else file URI. */
    static String uriOf(String filePath) {
        Path path = Path.of(filePath).toAbsolutePath().normalize();
        Path base = Path.of("").toAbsolutePath().normalize();
        if (!path.startsWith(base)) {
            return path.toUri().toString();
        }
        String relative = base.relativize(path).toString().replace('\\', '/');
        try {
            return new URI(null, null, relative, null).toASCIIString();
        } catch (URISyntaxException e) {
            return relative;
        }
    }
}
