package de.ibourk.cda;

/** Thrown when input is not a safe, well-formed HL7 CDA XML document within the configured limits. */
public final class CdaParseException extends Exception {

    private final int line;

    public CdaParseException(String message) {
        this(message, 0, null);
    }

    public CdaParseException(String message, int line) {
        this(message, line, null);
    }

    public CdaParseException(String message, int line, Throwable cause) {
        super(message, cause);
        this.line = Math.max(0, line);
    }

    public int line() {
        return line;
    }
}
