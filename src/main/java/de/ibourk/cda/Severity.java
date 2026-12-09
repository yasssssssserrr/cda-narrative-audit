package de.ibourk.cda;

/** Severity level of an audit finding, ordered from highest to lowest impact. */
public enum Severity {
    ERROR("error", "error"),
    WARNING("warning", "warning"),
    INFO("info", "note");

    private final String jsonName;
    private final String sarifLevel;

    Severity(String jsonName, String sarifLevel) {
        this.jsonName = jsonName;
        this.sarifLevel = sarifLevel;
    }

    public String jsonName() {
        return jsonName;
    }

    public String sarifLevel() {
        return sarifLevel;
    }

    /** True when this severity is at least as severe as {@code threshold}. */
    public boolean meetsOrExceeds(Severity threshold) {
        return this.ordinal() <= threshold.ordinal();
    }
}
