package de.ibourk.cda;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Configurable terminology validation for CDA coded elements.
 *
 * <p>Supports offline local JSON dictionaries ({@code --terminology <file.json>}) and an opt-in
 * FHIR R4 {@code CodeSystem/$validate-code} server ({@code --tx-server <url>}). Always reports
 * unavailable code systems explicitly rather than assuming codes are valid.
 */
public interface TerminologyChecker {

    enum Status {
        VALID,
        UNKNOWN_CODE,
        DISPLAY_MISMATCH,
        UNAVAILABLE
    }

    record Result(Status status, String detail) {
        public static Result valid() {
            return new Result(Status.VALID, null);
        }

        public static Result unknownCode(String detail) {
            return new Result(Status.UNKNOWN_CODE, detail);
        }

        public static Result displayMismatch(String expectedDisplay) {
            return new Result(Status.DISPLAY_MISMATCH, expectedDisplay);
        }

        public static Result unavailable(String reason) {
            return new Result(Status.UNAVAILABLE, reason);
        }
    }

    Result check(String codeSystem, String code, String displayName);

    /** Canonical FHIR system URI for common CDA OIDs, falling back to {@code urn:oid:<oid>}. */
    static String canonicalSystemUri(String oidOrUri) {
        if (oidOrUri == null || oidOrUri.isBlank()) {
            return null;
        }
        return switch (oidOrUri.trim()) {
            case CodeSyntax.OID_LOINC -> "http://loinc.org";
            case CodeSyntax.OID_SNOMED -> "http://snomed.info/sct";
            case CodeSyntax.OID_RXNORM -> "http://www.nlm.nih.gov/research/umls/rxnorm";
            case CodeSyntax.OID_CVX -> "http://hl7.org/fhir/sid/cvx";
            case CodeSyntax.OID_ICD10_CM -> "http://hl7.org/fhir/sid/icd-10-cm";
            case CodeSyntax.OID_ICD10_WHO -> "http://hl7.org/fhir/sid/icd-10";
            case CodeSyntax.OID_ICD10_GM -> "http://fhir.de/CodeSystem/bfarm/icd-10-gm";
            case CodeSyntax.OID_ATC -> "http://www.whocc.no/atc";
            case "2.16.840.1.113883.5.25" -> "http://terminology.hl7.org/CodeSystem/v3-Confidentiality";
            case "2.16.840.1.113883.5.1" -> "http://terminology.hl7.org/CodeSystem/v3-AdministrativeGender";
            case "2.16.840.1.113883.5.111" -> "http://terminology.hl7.org/CodeSystem/v3-RoleCode";
            case "2.16.840.1.113883.5.4", "2.16.840.1.113883.5.6" ->
                    "http://terminology.hl7.org/CodeSystem/v3-ActCode";
            default -> oidOrUri.contains(":") ? oidOrUri.trim() : "urn:oid:" + oidOrUri.trim();
        };
    }

    /** Offline JSON file lookup: {@code { "<oid-or-uri>": { "<code>": "<preferred display>" } }}. */
    static TerminologyChecker fromJsonFile(Path file) throws IOException {
        var mapper = new ObjectMapper();
        Map<String, Map<String, String>> raw = mapper.readValue(file.toFile(), new TypeReference<>() {
        });
        Map<String, Map<String, String>> normalized = new HashMap<>();
        for (var entry : raw.entrySet()) {
            normalized.put(entry.getKey().trim(), entry.getValue());
            String uri = canonicalSystemUri(entry.getKey());
            if (uri != null) {
                normalized.putIfAbsent(uri, entry.getValue());
            }
        }
        return new LocalChecker(normalized);
    }

    /** Opt-in remote FHIR R4 {@code CodeSystem/$validate-code} client with in-memory caching. */
    static TerminologyChecker fromFhirTxServer(String baseUrl) {
        String clean = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return new RemoteFhirTxChecker(clean);
    }

    /** Chains a primary checker with a fallback when the primary reports {@link Status#UNAVAILABLE}. */
    static TerminologyChecker chain(TerminologyChecker primary, TerminologyChecker fallback) {
        if (primary == null) {
            return fallback;
        }
        if (fallback == null) {
            return primary;
        }
        return (cs, code, display) -> {
            Result first = primary.check(cs, code, display);
            return first.status() == Status.UNAVAILABLE ? fallback.check(cs, code, display) : first;
        };
    }

    final class LocalChecker implements TerminologyChecker {
        private final Map<String, Map<String, String>> systems;

        LocalChecker(Map<String, Map<String, String>> systems) {
            this.systems = systems;
        }

        @Override
        public Result check(String codeSystem, String code, String displayName) {
            if (codeSystem == null || codeSystem.isBlank() || code == null || code.isBlank()) {
                return Result.unavailable("Missing codeSystem or code");
            }
            Map<String, String> codes = systems.get(codeSystem.trim());
            if (codes == null) {
                String uri = canonicalSystemUri(codeSystem);
                codes = uri != null ? systems.get(uri) : null;
            }
            if (codes == null) {
                return Result.unavailable("Code system '%s' is not present in local terminology file"
                        .formatted(codeSystem));
            }
            if (!codes.containsKey(code.trim())) {
                return Result.unknownCode("Code '%s' not found in local terminology for system '%s'"
                        .formatted(code, codeSystem));
            }
            String expected = codes.get(code.trim());
            if (expected != null && !expected.isBlank()
                    && displayName != null && !displayName.isBlank()
                    && !expected.trim().equalsIgnoreCase(displayName.trim())) {
                return Result.displayMismatch(expected.trim());
            }
            return Result.valid();
        }
    }

    final class RemoteFhirTxChecker implements TerminologyChecker {
        private static final ObjectMapper MAPPER = new ObjectMapper();
        private final String baseUrl;
        private final HttpClient http;
        private final Map<String, Result> cache = new ConcurrentHashMap<>();

        RemoteFhirTxChecker(String baseUrl) {
            this.baseUrl = baseUrl;
            this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        }

        @Override
        public Result check(String codeSystem, String code, String displayName) {
            String systemUri = canonicalSystemUri(codeSystem);
            if (systemUri == null || code == null || code.isBlank()) {
                return Result.unavailable("Missing codeSystem or code");
            }
            String cacheKey = systemUri + "|" + code + "|" + (displayName == null ? "" : displayName);
            return cache.computeIfAbsent(cacheKey, k -> query(systemUri, code.trim(), displayName));
        }

        private Result query(String systemUri, String code, String displayName) {
            try {
                var url = new StringBuilder(baseUrl)
                        .append("/CodeSystem/$validate-code?system=")
                        .append(enc(systemUri))
                        .append("&code=")
                        .append(enc(code));
                if (displayName != null && !displayName.isBlank()) {
                    url.append("&display=").append(enc(displayName.trim()));
                }
                HttpRequest req = HttpRequest.newBuilder(URI.create(url.toString()))
                        .timeout(Duration.ofSeconds(10))
                        .header("Accept", "application/fhir+json, application/json")
                        .GET()
                        .build();
                HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                    return Result.unavailable("Terminology server returned HTTP " + resp.statusCode()
                            + " for system '" + systemUri + "'");
                }
                return parseParameters(resp.body(), systemUri, code, displayName);
            } catch (Exception e) {
                return Result.unavailable("Terminology server unreachable for system '" + systemUri
                        + "': " + e.getMessage());
            }
        }

        private static Result parseParameters(String json, String systemUri, String code, String displayName)
                throws IOException {
            JsonNode root = MAPPER.readTree(json);
            JsonNode params = root.get("parameter");
            if (params == null || !params.isArray()) {
                return Result.unavailable("Unexpected terminology server response (missing Parameters.parameter)");
            }
            Boolean valid = null;
            String message = null;
            String preferredDisplay = null;
            for (JsonNode p : params) {
                String name = p.has("name") ? p.get("name").asText() : "";
                if ("result".equals(name) && p.has("valueBoolean")) {
                    valid = p.get("valueBoolean").asBoolean();
                } else if ("message".equals(name) && p.has("valueString")) {
                    message = p.get("valueString").asText();
                } else if ("display".equals(name) && p.has("valueString")) {
                    preferredDisplay = p.get("valueString").asText();
                }
            }
            if (valid == null) {
                return Result.unavailable("Terminology server response omitted boolean 'result'");
            }
            if (!valid) {
                String lowerMsg = message == null ? "" : message.toLowerCase();
                // Servers like tx.fhir.org report missing CodeSystem definitions with result=false.
                if (lowerMsg.contains("unknown code system")
                        || (lowerMsg.contains("definition for codesystem") && lowerMsg.contains("could not be found"))) {
                    return Result.unavailable(message);
                }
                // tx.fhir.org also returns result=false with "Wrong Display Name ..." when only @displayName differs.
                if (lowerMsg.contains("wrong display name")) {
                    return Result.displayMismatch(preferredDisplay != null ? preferredDisplay.trim() : message);
                }
                return Result.unknownCode(message != null && !message.isBlank()
                        ? message
                        : "Code '%s' rejected by terminology server for system '%s'".formatted(code, systemUri));
            }
            if (preferredDisplay != null && !preferredDisplay.isBlank()
                    && displayName != null && !displayName.isBlank()
                    && !preferredDisplay.trim().equalsIgnoreCase(displayName.trim())) {
                return Result.displayMismatch(preferredDisplay.trim());
            }
            return Result.valid();
        }

        private static String enc(String s) {
            return URLEncoder.encode(s, StandardCharsets.UTF_8);
        }
    }
}
