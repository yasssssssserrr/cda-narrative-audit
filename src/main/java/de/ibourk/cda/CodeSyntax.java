package de.ibourk.cda;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Offline syntax and check-digit validation for standard clinical code systems.
 *
 * <p>Validates code structure mathematically without external terminology servers:
 * LOINC (ISO 7064 Mod 10,2 / Luhn check digit), SNOMED CT (Verhoeff check digit),
 * ICD-10-CM/GM, WHO ATC, RxNorm, and CVX.
 */
public final class CodeSyntax {

    public static final String OID_LOINC = "2.16.840.1.113883.6.1";
    public static final String OID_SNOMED = "2.16.840.1.113883.6.96";
    public static final String OID_ICD10_CM = "2.16.840.1.113883.6.90";
    public static final String OID_ICD10_WHO = "2.16.840.1.113883.6.3";
    public static final String OID_ICD10_GM = "1.2.276.0.76.5.409";
    public static final String OID_ATC = "2.16.840.1.113883.6.73";
    public static final String OID_RXNORM = "2.16.840.1.113883.6.88";
    public static final String OID_CVX = "2.16.840.1.113883.12.292";

    private static final Pattern LOINC_NUMERIC = Pattern.compile("^\\d{1,7}-\\d$");
    private static final Pattern LOINC_PART = Pattern.compile("^(LA|LP|LL)\\d+-\\d$");
    private static final Pattern SNOMED_PATTERN = Pattern.compile("^[1-9]\\d{5,17}$");
    private static final Pattern ICD10_PATTERN = Pattern.compile("^[A-TV-Z][0-9][0-9A-Z](\\.[0-9A-Z]{1,4})?$");
    private static final Pattern ATC_PATTERN = Pattern.compile("^[A-Z]\\d{2}([A-Z]([A-Z](\\d{2})?)?)?$");
    private static final Pattern RXNORM_PATTERN = Pattern.compile("^[1-9]\\d{0,7}$");
    private static final Pattern CVX_PATTERN = Pattern.compile("^\\d{1,4}$");

    // Verhoeff dihedral group D5 tables for SNOMED CT SCTID check-digit validation.
    private static final int[][] VERHOEFF_D = {
            {0, 1, 2, 3, 4, 5, 6, 7, 8, 9},
            {1, 2, 3, 4, 0, 6, 7, 8, 9, 5},
            {2, 3, 4, 0, 1, 7, 8, 9, 5, 6},
            {3, 4, 0, 1, 2, 8, 9, 5, 6, 7},
            {4, 0, 1, 2, 3, 9, 5, 6, 7, 8},
            {5, 9, 8, 7, 6, 0, 4, 3, 2, 1},
            {6, 5, 9, 8, 7, 1, 0, 4, 3, 2},
            {7, 6, 5, 9, 8, 2, 1, 0, 4, 3},
            {8, 7, 6, 5, 9, 3, 2, 1, 0, 4},
            {9, 8, 7, 6, 5, 4, 3, 2, 1, 0}
    };
    private static final int[][] VERHOEFF_P = {
            {0, 1, 2, 3, 4, 5, 6, 7, 8, 9},
            {1, 5, 7, 6, 2, 8, 3, 0, 9, 4},
            {5, 8, 0, 3, 7, 9, 6, 1, 4, 2},
            {8, 9, 1, 6, 0, 4, 3, 5, 2, 7},
            {9, 4, 5, 3, 1, 2, 6, 8, 7, 0},
            {4, 2, 8, 6, 5, 7, 3, 9, 0, 1},
            {2, 7, 9, 3, 8, 0, 6, 4, 1, 5},
            {7, 0, 4, 6, 9, 1, 3, 2, 5, 8}
    };

    private CodeSyntax() {
    }

    /**
     * Returns an error explanation when {@code code} violates the known syntax or check digit
     * of {@code codeSystem}, or empty when valid or when {@code codeSystem} is not checked offline.
     */
    public static Optional<String> check(String code, String codeSystem) {
        if (code == null || code.isBlank() || codeSystem == null || codeSystem.isBlank()) {
            return Optional.empty();
        }
        String c = code.trim();
        return switch (codeSystem.trim()) {
            case OID_LOINC -> checkLoinc(c);
            case OID_SNOMED -> checkSnomed(c);
            case OID_ICD10_CM, OID_ICD10_WHO, OID_ICD10_GM -> checkIcd10(c);
            case OID_ATC -> checkAtc(c);
            case OID_RXNORM -> checkRxNorm(c);
            case OID_CVX -> checkCvx(c);
            default -> Optional.empty();
        };
    }

    private static Optional<String> checkLoinc(String code) {
        if (LOINC_PART.matcher(code).matches()) {
            return Optional.empty();
        }
        if (!LOINC_NUMERIC.matcher(code).matches()) {
            return Optional.of("Invalid LOINC syntax '%s' (expected '<digits>-<checkDigit>')".formatted(code));
        }
        int dash = code.indexOf('-');
        String base = code.substring(0, dash);
        int expected = loincCheckDigit(base);
        int actual = code.charAt(dash + 1) - '0';
        if (expected != actual) {
            return Optional.of("Invalid LOINC check digit in '%s' (expected check digit %d)".formatted(code, expected));
        }
        return Optional.empty();
    }

    static int loincCheckDigit(String baseDigits) {
        int sum = 0;
        boolean doubleIt = true;
        for (int i = baseDigits.length() - 1; i >= 0; i--) {
            int d = baseDigits.charAt(i) - '0';
            if (doubleIt) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            doubleIt = !doubleIt;
        }
        return (10 - (sum % 10)) % 10;
    }

    private static Optional<String> checkSnomed(String code) {
        if (!SNOMED_PATTERN.matcher(code).matches()) {
            return Optional.of("Invalid SNOMED CT concept ID '%s' (expected 6-18 digits)".formatted(code));
        }
        if (!verhoeffValid(code)) {
            return Optional.of("Invalid SNOMED CT Verhoeff check digit in '%s'".formatted(code));
        }
        return Optional.empty();
    }

    static boolean verhoeffValid(String digits) {
        int c = 0;
        for (int i = 0; i < digits.length(); i++) {
            int d = digits.charAt(digits.length() - 1 - i) - '0';
            c = VERHOEFF_D[c][VERHOEFF_P[i % 8][d]];
        }
        return c == 0;
    }

    private static Optional<String> checkIcd10(String code) {
        if (!ICD10_PATTERN.matcher(code).matches()) {
            return Optional.of("Invalid ICD-10 code syntax '%s'".formatted(code));
        }
        return Optional.empty();
    }

    private static Optional<String> checkAtc(String code) {
        if (!ATC_PATTERN.matcher(code).matches()) {
            return Optional.of("Invalid WHO ATC code syntax '%s'".formatted(code));
        }
        return Optional.empty();
    }

    private static Optional<String> checkRxNorm(String code) {
        if (!RXNORM_PATTERN.matcher(code).matches()) {
            return Optional.of("Invalid RxNorm CUI '%s' (expected numeric identifier)".formatted(code));
        }
        return Optional.empty();
    }

    private static Optional<String> checkCvx(String code) {
        if (!CVX_PATTERN.matcher(code).matches()) {
            return Optional.of("Invalid CVX vaccine code '%s' (expected 1-4 digits)".formatted(code));
        }
        return Optional.empty();
    }
}
