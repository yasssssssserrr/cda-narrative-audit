package de.ibourk.cda;

/**
 * Stable audit rule identifiers, default severities, and documentation links.
 * Each rule corresponds to an anchor in {@code docs/RULES.md}.
 */
public enum Rule {
    CDA_N001("CDA-N001", Severity.ERROR, "BrokenNarrativeReference",
            "Entry reference fragment does not match any ID in the document"),
    CDA_N002("CDA-N002", Severity.WARNING, "NonFragmentReference",
            "Entry reference value is missing or does not begin with '#'"),
    CDA_N003("CDA-N003", Severity.ERROR, "ReferenceOutsideNarrative",
            "Entry reference points to an ID outside any section narrative block"),
    CDA_N004("CDA-N004", Severity.ERROR, "DuplicateId",
            "Duplicate ID attribute value in document"),
    CDA_N005("CDA-N005", Severity.INFO, "UnreferencedNarrativeId",
            "Narrative element with ID is not referenced by any entry"),
    CDA_N006("CDA-N006", Severity.INFO, "UnlinkedCodedEntry",
            "Coded entry statement has no narrative text or originalText reference"),
    CDA_N007("CDA-N007", Severity.WARNING, "MissingDisplayName",
            "Coded element has @code and codeSystem/codeSystemName but no @displayName"),
    CDA_N008("CDA-N008", Severity.ERROR, "EmptyOrMissingSectionText",
            "Section contains entries but has missing or empty narrative text"),
    CDA_N009("CDA-N009", Severity.WARNING, "NarrativeCodeTextMismatch",
            "Coded element originalText reference shares no clinical terms with its @displayName"),
    CDA_N010("CDA-N010", Severity.WARNING, "CrossSectionReference",
            "Entry reference resolves to a narrative ID in a different section"),
    CDA_T001("CDA-T001", Severity.WARNING, "InvalidCodeSyntax",
            "Coded element fails offline syntax or check-digit validation for its codeSystem"),
    CDA_T002("CDA-T002", Severity.ERROR, "UnknownTerminologyCode",
            "Coded element code was rejected by the configured terminology source"),
    CDA_T003("CDA-T003", Severity.WARNING, "DisplayNameMismatch",
            "Coded element @displayName does not match the configured terminology source"),
    CDA_T004("CDA-T004", Severity.INFO, "TerminologyNotChecked",
            "Code system could not be checked by the configured terminology source"),
    CDA_X001("CDA-X001", Severity.ERROR, "XsdValidationError",
            "Document failed XML Schema (XSD) validation"),
    CDA_S001("CDA-S001", Severity.ERROR, "SchematronError",
            "Document failed a Schematron assertion or report constraint"),
    CDA_S002("CDA-S002", Severity.WARNING, "SchematronWarning",
            "Document triggered a Schematron warning constraint"),
    CDA_P001("CDA-P001", Severity.ERROR, "InvalidCdaInput",
            "Input could not be parsed as a valid HL7 CDA document");

    public static final String DOCS_BASE_URL =
            "https://github.com/yasssssssserrr/cda-narrative-audit/blob/main/docs/RULES.md#";

    private final String id;
    private final Severity severity;
    private final String name;
    private final String description;

    Rule(String id, Severity severity, String name, String description) {
        this.id = id;
        this.severity = severity;
        this.name = name;
        this.description = description;
    }

    public String id() {
        return id;
    }

    public Severity severity() {
        return severity;
    }

    public String ruleName() {
        return name;
    }

    public String description() {
        return description;
    }

    /** Relative link to this rule in docs/RULES.md. */
    public String docPath() {
        return "docs/RULES.md#" + id.toLowerCase();
    }

    /** Full documentation URL used in SARIF and JSON outputs. */
    public String docUrl() {
        return DOCS_BASE_URL + id.toLowerCase();
    }
}
