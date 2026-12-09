package de.ibourk.cda;

import java.util.List;

/** Renders audit reports as Markdown for {@code $GITHUB_STEP_SUMMARY} or pull request comments. */
public final class MarkdownReport {

    /** GitHub caps a step summary at 1 MiB, so very noisy files cap the listed findings. */
    private static final int MAX_FINDINGS_PER_FILE = 50;

    private MarkdownReport() {
    }

    public static String render(List<DocumentReport> reports, Severity failOn) {
        long failed = reports.stream().filter(r -> r.failsAt(failOn)).count();
        long errors = reports.stream().mapToLong(DocumentReport::errorCount).sum();
        long warnings = reports.stream().mapToLong(DocumentReport::warningCount).sum();
        long infos = reports.stream().mapToLong(DocumentReport::infoCount).sum();

        var md = new StringBuilder("## CDA narrative audit\n\n");
        md.append("| Files | Passed | Failed | Errors | Warnings | Info |\n");
        md.append("|---:|---:|---:|---:|---:|---:|\n");
        md.append("| %d | %d | %d | %d | %d | %d |%n".formatted(
                reports.size(), reports.size() - failed, failed, errors, warnings, infos));

        md.append("\n| File | Status | Score | Errors | Warnings | Info |\n");
        md.append("|---|---|---:|---:|---:|---:|\n");
        for (DocumentReport r : reports) {
            String status = r.failsAt(failOn) ? "FAIL" : "PASS";
            md.append("| `%s` | %s | %d/100 | %d | %d | %d |%n".formatted(
                    escape(r.file().replace('\\', '/')),
                    status,
                    r.score(),
                    r.errorCount(),
                    r.warningCount(),
                    r.infoCount()));
        }

        for (DocumentReport r : reports) {
            if (!r.findings().isEmpty()) {
                appendDetails(md, r, failOn);
            }
        }
        return md.toString();
    }

    private static void appendDetails(StringBuilder md, DocumentReport r, Severity failOn) {
        String status = r.failsAt(failOn) ? "FAIL" : "PASS";
        md.append("\n<details><summary>")
                .append(escape(r.file().replace('\\', '/')))
                .append(" — ")
                .append(status)
                .append(" (score ")
                .append(r.score())
                .append("/100, ")
                .append(r.findings().size())
                .append(" finding(s))</summary>\n\n");

        r.findings().stream().limit(MAX_FINDINGS_PER_FILE).forEach(f -> {
            String loc = f.line() > 0 ? "line " + f.line() + ", `" + escape(f.xpath()) + "`" : "`" + escape(f.xpath()) + "`";
            md.append("- **[")
                    .append(f.ruleId())
                    .append("](")
                    .append(f.docUrl())
                    .append(")** (`")
                    .append(f.severity().jsonName())
                    .append("`, ")
                    .append(loc)
                    .append("): ")
                    .append(escape(f.message()))
                    .append('\n');
        });
        if (r.findings().size() > MAX_FINDINGS_PER_FILE) {
            md.append("- ... and ").append(r.findings().size() - MAX_FINDINGS_PER_FILE).append(" more\n");
        }
        md.append("\n</details>\n");
    }

    /** Escapes untrusted XML content before embedding in Markdown/HTML summary blocks. */
    private static String escape(String s) {
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("|", "\\|")
                .replaceAll("\\s+", " ");
    }
}
