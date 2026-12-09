package de.ibourk.cda;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Command-line interface:
 * {@code cda-audit audit <file-or-folder>... [--json <file>] [--sarif <file>] [--markdown <file>]
 * [--fail-on error|warning]}
 *
 * <p>Exit codes: 0 clean, 1 findings at or above {@code --fail-on}, 2 usage or I/O error.
 */
public final class Cli {

    public static final String TOOL_NAME = "cda-narrative-audit";
    public static final String TOOL_VERSION = "1.0.0";

    public static final int EXIT_CLEAN = 0;
    public static final int EXIT_FINDINGS = 1;
    public static final int EXIT_USAGE_OR_IO = 2;

    private static final String USAGE =
            "usage: cda-audit audit <file-or-folder>... [--json <file>] [--sarif <file>] "
                    + "[--markdown <file>] [--fail-on error|warning]";

    private Cli() {
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        return run(args, out, err, new CdaXmlParser());
    }

    static int run(String[] args, PrintStream out, PrintStream err, CdaXmlParser parser) {
        if (args.length == 0) {
            return usage(err, "missing command");
        }
        if ("--help".equals(args[0]) || "-h".equals(args[0])) {
            out.println(USAGE);
            return EXIT_CLEAN;
        }
        if ("--version".equals(args[0]) || "-V".equals(args[0])) {
            out.println(TOOL_NAME + " " + TOOL_VERSION);
            return EXIT_CLEAN;
        }
        if (!"audit".equals(args[0])) {
            return usage(err, "unknown command: " + args[0]);
        }

        List<Path> inputs = new ArrayList<>();
        Path jsonOut = null;
        Path sarifOut = null;
        Path markdownOut = null;
        Severity failOn = Severity.ERROR;

        for (int i = 1; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--help", "-h" -> {
                    out.println(USAGE);
                    return EXIT_CLEAN;
                }
                case "--json" -> {
                    if (++i == args.length) {
                        return usage(err, "--json needs a file path");
                    }
                    jsonOut = Path.of(args[i]);
                }
                case "--sarif" -> {
                    if (++i == args.length) {
                        return usage(err, "--sarif needs a file path");
                    }
                    sarifOut = Path.of(args[i]);
                }
                case "--markdown" -> {
                    if (++i == args.length) {
                        return usage(err, "--markdown needs a file path");
                    }
                    markdownOut = Path.of(args[i]);
                }
                case "--fail-on" -> {
                    if (++i == args.length) {
                        return usage(err, "--fail-on needs 'error' or 'warning'");
                    }
                    Severity parsed = parseFailOn(args[i]);
                    if (parsed == null) {
                        return usage(err, "invalid --fail-on value '" + args[i] + "' (expected error or warning)");
                    }
                    failOn = parsed;
                }
                default -> {
                    if (arg.startsWith("-")) {
                        return usage(err, "unknown option: " + arg);
                    }
                    inputs.add(Path.of(arg));
                }
            }
        }

        if (inputs.isEmpty()) {
            return usage(err, "no input files or folders given");
        }

        List<Path> files;
        try {
            files = collectFiles(inputs);
        } catch (IOException | IllegalArgumentException e) {
            err.println(e.getMessage());
            return EXIT_USAGE_OR_IO;
        }

        if (files.isEmpty()) {
            return usage(err, "no .xml files found in given folder(s)");
        }

        Severity threshold = failOn;
        List<DocumentReport> reports = new ArrayList<>(files.size());
        for (Path file : files) {
            DocumentReport report = auditFile(parser, file);
            reports.add(report);
            printReport(report, threshold, out);
        }

        long failedCount = reports.stream().filter(r -> r.failsAt(threshold)).count();
        long totalErrors = reports.stream().mapToLong(DocumentReport::errorCount).sum();
        long totalWarnings = reports.stream().mapToLong(DocumentReport::warningCount).sum();
        long totalInfos = reports.stream().mapToLong(DocumentReport::infoCount).sum();
        out.printf("%d file(s), %d passed, %d failed (%d error(s), %d warning(s), %d info)%n",
                reports.size(), reports.size() - failedCount, failedCount, totalErrors, totalWarnings, totalInfos);

        if (jsonOut != null && !writeReport(jsonOut, JsonReport.render(reports, failOn), err)) {
            return EXIT_USAGE_OR_IO;
        }
        if (sarifOut != null && !writeReport(sarifOut, SarifReport.render(reports), err)) {
            return EXIT_USAGE_OR_IO;
        }
        if (markdownOut != null && !writeReport(markdownOut, MarkdownReport.render(reports, failOn), err)) {
            return EXIT_USAGE_OR_IO;
        }

        return failedCount == 0 ? EXIT_CLEAN : EXIT_FINDINGS;
    }

    private static DocumentReport auditFile(CdaXmlParser parser, Path file) {
        String label = file.toString().replace('\\', '/');
        try {
            ParsedDocument parsed = parser.parse(file);
            return CdaAuditor.audit(label, parsed);
        } catch (CdaParseException e) {
            return CdaAuditor.parseFailure(label, e.getMessage(), e.line());
        } catch (IOException e) {
            return CdaAuditor.parseFailure(label, "I/O error reading file: " + e.getMessage(), 0);
        }
    }

    private static List<Path> collectFiles(List<Path> inputs) throws IOException {
        var result = new ArrayList<Path>();
        for (Path input : inputs) {
            if (Files.isDirectory(input)) {
                try (Stream<Path> walk = Files.walk(input)) {
                    walk.filter(p -> Files.isRegularFile(p)
                                    && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".xml"))
                            .sorted(Comparator.comparing(p -> p.toString().replace('\\', '/')))
                            .forEach(result::add);
                }
            } else if (Files.isRegularFile(input)) {
                result.add(input);
            } else {
                throw new IllegalArgumentException("not a file or folder: " + input);
            }
        }
        return result;
    }

    private static void printReport(DocumentReport report, Severity failOn, PrintStream out) {
        String status = report.failsAt(failOn) ? "FAIL" : "PASS";
        out.printf("%s %s (score %d/100; %d error(s), %d warning(s), %d info)%n",
                status,
                report.file(),
                report.score(),
                report.errorCount(),
                report.warningCount(),
                report.infoCount());

        for (Finding f : report.findings()) {
            if (f.severity().meetsOrExceeds(failOn)) {
                String loc = f.line() > 0 ? "line " + f.line() + ", " + f.xpath() : f.xpath();
                out.printf("  [%s %s] (%s) %s [%s]%n",
                        f.ruleId(), f.severity().jsonName(), loc, f.message(), f.rule().docPath());
            }
        }
    }

    private static boolean writeReport(Path path, String content, PrintStream err) {
        try {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(path, content, StandardCharsets.UTF_8);
            return true;
        } catch (IOException e) {
            err.println("cannot write " + path + ": " + e.getMessage());
            return false;
        }
    }

    private static Severity parseFailOn(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "error" -> Severity.ERROR;
            case "warning" -> Severity.WARNING;
            default -> null;
        };
    }

    private static int usage(PrintStream err, String problem) {
        err.println(problem);
        err.println(USAGE);
        return EXIT_USAGE_OR_IO;
    }
}
