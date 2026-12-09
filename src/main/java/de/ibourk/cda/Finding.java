package de.ibourk.cda;

/** One audit finding tied to a rule, severity, XPath, and 1-based XML line number (0 when unknown). */
public record Finding(
        Rule rule,
        Severity severity,
        String xpath,
        int line,
        String message) {

    public Finding(Rule rule, String xpath, int line, String message) {
        this(rule, rule.severity(), xpath, line, message);
    }

    public String ruleId() {
        return rule.id();
    }

    public String docUrl() {
        return rule.docUrl();
    }
}
