package de.ibourk.cda;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Pure domain rule engine for CDA narrative-to-entry integrity.
 *
 * <p>Scoring formula (0 to 100): {@code max(0, 100 - 15 * errors - 5 * warnings)}.
 * Informational findings do not deduct points; unparseable inputs score 0.
 */
public final class CdaAuditor {

    public static final int ERROR_PENALTY = 15;
    public static final int WARNING_PENALTY = 5;

    private static final int MAX_DRIFT_NARRATIVE_CHARS = 160;
    private static final Pattern NON_ALNUM = Pattern.compile("[^\\p{L}\\p{Nd}]+");
    private static final Set<String> STOPWORDS = Set.of(
            "the", "and", "for", "with", "without", "from", "into", "that", "this", "not", "nos",
            "der", "die", "das", "und", "mit", "ohne", "von", "zur", "zum", "bei",
            "unspecified", "finding", "disorder", "disease", "syndrome", "condition", "problem",
            "allergy", "substance", "clinical", "history", "narrative", "oral", "tablet", "capsule",
            "solution", "injection", "mg", "ml", "mcg", "dose", "daily");

    private CdaAuditor() {
    }

    public static DocumentReport audit(String fileLabel, ParsedDocument doc) {
        return audit(fileLabel, doc, null, List.of());
    }

    public static DocumentReport audit(
            String fileLabel, ParsedDocument doc, TerminologyChecker txChecker, List<Finding> extraFindings) {
        var findings = new ArrayList<Finding>();
        if (extraFindings != null) {
            findings.addAll(extraFindings);
        }

        // Index all ID definitions and detect duplicates (CDA-N004).
        Map<String, ParsedDocument.IdDefinition> firstById = new HashMap<>();
        Set<String> narrativeIds = new HashSet<>();
        Set<String> allIds = new HashSet<>();
        for (ParsedDocument.IdDefinition def : doc.idDefinitions()) {
            allIds.add(def.id());
            if (def.inNarrative()) {
                narrativeIds.add(def.id());
            }
            ParsedDocument.IdDefinition first = firstById.putIfAbsent(def.id(), def);
            if (first != null) {
                findings.add(new Finding(
                        Rule.CDA_N004,
                        def.xpath(),
                        def.line(),
                        "Duplicate ID '%s' (first defined at line %d, %s)".formatted(
                                def.id(), first.line(), first.xpath())));
            }
        }

        // Check every entry text/originalText reference (CDA-N001, CDA-N002, CDA-N003).
        Set<String> referencedIds = new HashSet<>();
        for (ParsedDocument.EntryReference ref : doc.entryReferences()) {
            String value = ref.rawValue();
            if (!ref.hasValueAttribute() || value == null || value.isBlank()) {
                findings.add(new Finding(
                        Rule.CDA_N002,
                        ref.xpath(),
                        ref.line(),
                        "Entry reference has missing or blank @value; expected '#<ID>'"));
                continue;
            }
            if (!value.startsWith("#")) {
                findings.add(new Finding(
                        Rule.CDA_N002,
                        ref.xpath(),
                        ref.line(),
                        "Entry reference value '%s' does not begin with '#'".formatted(value)));
                continue;
            }
            String targetId = value.substring(1);
            if (targetId.isEmpty()) {
                findings.add(new Finding(
                        Rule.CDA_N001,
                        ref.xpath(),
                        ref.line(),
                        "Entry reference value '#' has an empty target ID"));
                continue;
            }
            referencedIds.add(targetId);
            if (!allIds.contains(targetId)) {
                findings.add(new Finding(
                        Rule.CDA_N001,
                        ref.xpath(),
                        ref.line(),
                        "Broken narrative reference '#%s': no element with ID='%s' in document".formatted(
                                targetId, targetId)));
            } else if (!narrativeIds.contains(targetId)) {
                ParsedDocument.IdDefinition target = firstById.get(targetId);
                findings.add(new Finding(
                        Rule.CDA_N003,
                        ref.xpath(),
                        ref.line(),
                        "Reference '#%s' targets element outside section/text (line %d, %s)".formatted(
                                targetId, target.line(), target.xpath())));
            } else {
                ParsedDocument.IdDefinition target = firstById.get(targetId);
                if (ref.sectionXpath() != null && target != null && target.sectionXpath() != null
                        && !ref.sectionXpath().equals(target.sectionXpath())) {
                    findings.add(new Finding(
                            Rule.CDA_N010,
                            ref.xpath(),
                            ref.line(),
                            "Cross-section reference '#%s': entry is in %s but target ID is in %s (line %d) — review alignment"
                                    .formatted(targetId, ref.sectionXpath(), target.sectionXpath(), target.line())));
                }
            }
        }

        // Unreferenced narrative IDs (CDA-N005, info). Report once per distinct narrative ID.
        Set<String> reportedUnreferenced = new HashSet<>();
        for (ParsedDocument.IdDefinition def : doc.idDefinitions()) {
            if (def.inNarrative() && !referencedIds.contains(def.id()) && reportedUnreferenced.add(def.id())) {
                findings.add(new Finding(
                        Rule.CDA_N005,
                        def.xpath(),
                        def.line(),
                        "Narrative element with ID='%s' is not referenced by any entry".formatted(def.id())));
            }
        }

        // Coded entry statements without any narrative reference (CDA-N006, info).
        for (ParsedDocument.EntryStatement stmt : doc.entryStatements()) {
            if (!stmt.hasNullFlavor() && stmt.hasCodedElement() && !stmt.hasNarrativeReference()) {
                findings.add(new Finding(
                        Rule.CDA_N006,
                        stmt.xpath(),
                        stmt.line(),
                        "Coded <%s> entry has no text/reference or originalText/reference linking to narrative"
                                .formatted(stmt.elementName())));
            }
        }

        // Missing @displayName (CDA-N007), offline code syntax (CDA-T001), and optional terminology validation (CDA-T002..T004).
        Set<String> reportedUnavailableSystems = new HashSet<>();
        for (ParsedDocument.CodedElement coded : doc.codedElements()) {
            if (coded.hasNullFlavor()) {
                continue;
            }
            if (coded.displayName() == null || coded.displayName().isBlank()) {
                findings.add(new Finding(
                        Rule.CDA_N007,
                        coded.xpath(),
                        coded.line(),
                        "Coded <%s code=\"%s\"> is missing @displayName".formatted(
                                coded.elementName(), coded.code())));
            }
            Optional<String> syntaxProblem = CodeSyntax.check(coded.code(), coded.codeSystem());
            if (syntaxProblem.isPresent()) {
                findings.add(new Finding(
                        Rule.CDA_T001,
                        coded.xpath(),
                        coded.line(),
                        "<%s>: %s".formatted(coded.elementName(), syntaxProblem.get())));
            }
            if (txChecker != null && coded.codeSystem() != null && !coded.codeSystem().isBlank()) {
                TerminologyChecker.Result tx = txChecker.check(coded.codeSystem(), coded.code(), coded.displayName());
                switch (tx.status()) {
                    case UNKNOWN_CODE -> findings.add(new Finding(
                            Rule.CDA_T002,
                            coded.xpath(),
                            coded.line(),
                            "<%s code=\"%s\">: %s".formatted(coded.elementName(), coded.code(), tx.detail())));
                    case DISPLAY_MISMATCH -> findings.add(new Finding(
                            Rule.CDA_T003,
                            coded.xpath(),
                            coded.line(),
                            "<%s code=\"%s\"> @displayName \"%s\" differs from preferred \"%s\""
                                    .formatted(coded.elementName(), coded.code(), coded.displayName(), tx.detail())));
                    case UNAVAILABLE -> {
                        if (reportedUnavailableSystems.add(coded.codeSystem())) {
                            findings.add(new Finding(
                                    Rule.CDA_T004,
                                    coded.xpath(),
                                    coded.line(),
                                    "Terminology not checked for system '%s': %s"
                                            .formatted(coded.codeSystem(), tx.detail())));
                        }
                    }
                    case VALID -> {
                        // Validated cleanly.
                    }
                }
            }
        }

        // Narrative-to-code text drift on direct originalText/reference links (CDA-N009, warning).
        // Skip non-English documents (e.g. de-AT ELGA) where local narrative legitimately pairs with English displayName.
        if (isEnglishOrUnspecified(doc.languageCode())) {
            for (ParsedDocument.CodedNarrativeLink link : doc.codedNarrativeLinks()) {
                String narrativeText = doc.narrativeTextById().get(link.targetId());
                if (narrativeText == null || narrativeText.isBlank()
                        || narrativeText.length() > MAX_DRIFT_NARRATIVE_CHARS) {
                    continue;
                }
                if (hasZeroTermOverlap(narrativeText, link.displayName())) {
                    findings.add(new Finding(
                            Rule.CDA_N009,
                            link.xpath(),
                            link.line(),
                            "Potential narrative-to-code mismatch: narrative '#%s' (\"%s\") shares no terms with @displayName (\"%s\")"
                                    .formatted(link.targetId(), truncate(narrativeText, 60), truncate(link.displayName(), 60))));
                }
            }
        }

        // Sections with entries but missing or empty narrative text (CDA-N008, error).
        for (ParsedDocument.SectionInfo section : doc.sections()) {
            if (section.directEntryCount() > 0 && (!section.hasTextElement() || !section.hasNonEmptyNarrative())) {
                String reason = section.hasTextElement() ? "empty <text>" : "missing <text>";
                findings.add(new Finding(
                        Rule.CDA_N008,
                        section.xpath(),
                        section.line(),
                        "Section has %d entry element(s) but %s narrative block".formatted(
                                section.directEntryCount(), reason)));
            }
        }

        findings.sort(Comparator.comparingInt(Finding::line)
                .thenComparing(Finding::ruleId)
                .thenComparing(Finding::xpath));

        return buildReport(fileLabel, doc.documentId(), findings, false);
    }

    /** Creates a report for an input that could not be parsed as HL7 CDA. */
    public static DocumentReport parseFailure(String fileLabel, String reason, int line) {
        var finding = new Finding(Rule.CDA_P001, "/", Math.max(0, line), reason);
        return buildReport(fileLabel, null, List.of(finding), true);
    }

    public static int computeScore(long errors, long warnings) {
        long raw = 100L - (errors * ERROR_PENALTY) - (warnings * WARNING_PENALTY);
        return (int) Math.max(0L, Math.min(100L, raw));
    }

    private static DocumentReport buildReport(
            String fileLabel, String documentId, List<Finding> findings, boolean parseFailed) {
        var byRule = new TreeMap<String, Long>();
        var bySeverity = new LinkedHashMap<String, Long>();
        bySeverity.put(Severity.ERROR.jsonName(), 0L);
        bySeverity.put(Severity.WARNING.jsonName(), 0L);
        bySeverity.put(Severity.INFO.jsonName(), 0L);

        for (Finding f : findings) {
            byRule.merge(f.ruleId(), 1L, Long::sum);
            bySeverity.merge(f.severity().jsonName(), 1L, Long::sum);
        }

        int score = parseFailed
                ? 0
                : computeScore(
                        bySeverity.get(Severity.ERROR.jsonName()),
                        bySeverity.get(Severity.WARNING.jsonName()));
        return new DocumentReport(
                fileLabel,
                documentId,
                score,
                Collections.unmodifiableMap(byRule),
                Collections.unmodifiableMap(bySeverity),
                List.copyOf(findings));
    }

    static boolean hasZeroTermOverlap(String narrativeText, String displayName) {
        Set<String> narrTokens = clinicalTokens(narrativeText);
        Set<String> dispTokens = clinicalTokens(displayName);
        if (narrTokens.isEmpty() || dispTokens.isEmpty()) {
            return false;
        }
        for (String a : narrTokens) {
            for (String b : dispTokens) {
                if (a.equals(b) || sharesClinicalStem(a, b)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Set<String> clinicalTokens(String text) {
        var tokens = new HashSet<String>();
        for (String part : NON_ALNUM.split(text.toLowerCase(Locale.ROOT))) {
            if (part.length() >= 3 && !STOPWORDS.contains(part)) {
                tokens.add(part);
            }
        }
        return tokens;
    }

    private static boolean isEnglishOrUnspecified(String languageCode) {
        if (languageCode == null || languageCode.isBlank()) {
            return true;
        }
        String lower = languageCode.trim().toLowerCase(Locale.ROOT);
        return lower.equals("en") || lower.startsWith("en-");
    }

    private static boolean sharesClinicalStem(String a, String b) {
        if (a.equals(b + "s") || b.equals(a + "s") || a.equals(b + "es") || b.equals(a + "es")) {
            return true;
        }
        int minLen = Math.min(a.length(), b.length());
        if (minLen < 4) {
            return false;
        }
        int prefix = Math.min(minLen, 5);
        return a.regionMatches(0, b, 0, prefix);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}
