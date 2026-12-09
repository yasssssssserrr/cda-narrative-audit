package de.ibourk.cda;

import de.ibourk.cda.map.CcdExtract;
import de.ibourk.cda.map.CdaClinicalExtractor;
import de.ibourk.cda.map.CdaToFhirMapper;
import de.ibourk.cda.map.LossReport;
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
            "usage:\n"
                    + "  cda-audit audit <file-or-folder>... [--json <file>] [--sarif <file>] "
                    + "[--markdown <file>] [--html <file>] [--xsd <schema.xsd>] [--schematron <rules.sch>] "
                    + "[--terminology <codes.json>] [--tx-server <url>] [--fail-on error|warning]\n"
                    + "  cda-audit map <cda.xml> --out <bundle.json> [--loss-report <loss.json>] "
                    + "[--loss-markdown <loss.md>] [--loss-html <loss.html>]";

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
        if ("map".equals(args[0])) {
            return runMap(args, out, err, new CdaClinicalExtractor(parser.maxBytes()));
        }
        if (!"audit".equals(args[0])) {
            return usage(err, "unknown command: " + args[0]);
        }

        List<Path> inputs = new ArrayList<>();
        Path jsonOut = null;
        Path sarifOut = null;
        Path markdownOut = null;
        Path htmlOut = null;
        Path xsdPath = null;
        Path schPath = null;
        Path terminologyPath = null;
        String txServer = System.getenv("CDA_TX_SERVER");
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
                case "--html" -> {
                    if (++i == args.length) {
                        return usage(err, "--html needs a file path");
                    }
                    htmlOut = Path.of(args[i]);
                }
                case "--xsd" -> {
                    if (++i == args.length) {
                        return usage(err, "--xsd needs a schema file path");
                    }
                    xsdPath = Path.of(args[i]);
                }
                case "--schematron" -> {
                    if (++i == args.length) {
                        return usage(err, "--schematron needs a .sch file path");
                    }
                    schPath = Path.of(args[i]);
                }
                case "--terminology" -> {
                    if (++i == args.length) {
                        return usage(err, "--terminology needs a JSON file path");
                    }
                    terminologyPath = Path.of(args[i]);
                }
                case "--tx-server" -> {
                    if (++i == args.length) {
                        return usage(err, "--tx-server needs a base URL");
                    }
                    txServer = args[i];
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

        XsdValidator xsdValidator = null;
        if (xsdPath != null) {
            if (!Files.isRegularFile(xsdPath)) {
                err.println("XSD schema file not found: " + xsdPath);
                return EXIT_USAGE_OR_IO;
            }
            try {
                xsdValidator = new XsdValidator(xsdPath);
            } catch (Exception e) {
                err.println("cannot load XSD schema " + xsdPath + ": " + e.getMessage());
                return EXIT_USAGE_OR_IO;
            }
        }

        SchematronValidator schValidator = null;
        if (schPath != null) {
            if (!Files.isRegularFile(schPath)) {
                err.println("Schematron file not found: " + schPath);
                return EXIT_USAGE_OR_IO;
            }
            try {
                schValidator = new SchematronValidator(schPath);
            } catch (Exception e) {
                err.println("cannot load Schematron file " + schPath + ": " + e.getMessage());
                return EXIT_USAGE_OR_IO;
            }
        }

        TerminologyChecker txChecker = null;
        if (terminologyPath != null) {
            if (!Files.isRegularFile(terminologyPath)) {
                err.println("terminology file not found: " + terminologyPath);
                return EXIT_USAGE_OR_IO;
            }
            try {
                txChecker = TerminologyChecker.fromJsonFile(terminologyPath);
            } catch (IOException e) {
                err.println("cannot load terminology file " + terminologyPath + ": " + e.getMessage());
                return EXIT_USAGE_OR_IO;
            }
        }
        if (txServer != null && !txServer.isBlank()) {
            txChecker = TerminologyChecker.chain(txChecker, TerminologyChecker.fromFhirTxServer(txServer));
        }

        Severity threshold = failOn;
        List<DocumentReport> reports = new ArrayList<>(files.size());
        for (Path file : files) {
            DocumentReport report = auditFile(parser, file, xsdValidator, schValidator, txChecker);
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
        if (htmlOut != null && !writeReport(htmlOut, HtmlReport.render(reports, failOn), err)) {
            return EXIT_USAGE_OR_IO;
        }

        return failedCount == 0 ? EXIT_CLEAN : EXIT_FINDINGS;
    }

    private static int runMap(String[] args, PrintStream out, PrintStream err, CdaClinicalExtractor extractor) {
        Path input = null;
        Path bundleOut = null;
        Path lossJsonOut = null;
        Path lossMdOut = null;
        Path lossHtmlOut = null;

        for (int i = 1; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--help", "-h" -> {
                    out.println(USAGE);
                    return EXIT_CLEAN;
                }
                case "--out" -> {
                    if (++i == args.length) {
                        return usage(err, "--out needs a file path");
                    }
                    bundleOut = Path.of(args[i]);
                }
                case "--loss-report" -> {
                    if (++i == args.length) {
                        return usage(err, "--loss-report needs a file path");
                    }
                    lossJsonOut = Path.of(args[i]);
                }
                case "--loss-markdown" -> {
                    if (++i == args.length) {
                        return usage(err, "--loss-markdown needs a file path");
                    }
                    lossMdOut = Path.of(args[i]);
                }
                case "--loss-html" -> {
                    if (++i == args.length) {
                        return usage(err, "--loss-html needs a file path");
                    }
                    lossHtmlOut = Path.of(args[i]);
                }
                default -> {
                    if (arg.startsWith("-")) {
                        return usage(err, "unknown option: " + arg);
                    }
                    if (input != null) {
                        return usage(err, "map accepts exactly one CDA input file");
                    }
                    input = Path.of(arg);
                }
            }
        }

        if (input == null) {
            return usage(err, "missing CDA input file");
        }
        if (bundleOut == null) {
            return usage(err, "--out <bundle.json> is required");
        }
        if (!Files.isRegularFile(input)) {
            err.println("not a file: " + input);
            return EXIT_USAGE_OR_IO;
        }

        String label = input.toString().replace('\\', '/');
        CcdExtract extracted;
        try {
            extracted = extractor.extract(input);
        } catch (CdaParseException e) {
            err.println("FAIL " + label + ": " + e.getMessage());
            return EXIT_FINDINGS;
        } catch (IOException e) {
            err.println("cannot read " + input + ": " + e.getMessage());
            return EXIT_USAGE_OR_IO;
        }

        CdaToFhirMapper.MappingResult result = CdaToFhirMapper.map(label, extracted);
        if (!writeReport(bundleOut, result.bundleJson(), err)) {
            return EXIT_USAGE_OR_IO;
        }
        LossReport loss = result.lossReport();
        if (lossJsonOut != null && !writeReport(lossJsonOut, loss.toJson(), err)) {
            return EXIT_USAGE_OR_IO;
        }
        if (lossMdOut != null && !writeReport(lossMdOut, loss.toMarkdown(), err)) {
            return EXIT_USAGE_OR_IO;
        }
        if (lossHtmlOut != null && !writeReport(lossHtmlOut, loss.toHtml(), err)) {
            return EXIT_USAGE_OR_IO;
        }

        out.printf("MAPPED %s -> %s (%s)%n",
                label, bundleOut.toString().replace('\\', '/'), loss.resourcesGenerated());
        out.printf("Loss report (lossy): %d mapped item(s), %d unmapped/dropped item(s)%n",
                loss.mapped().size(), loss.unmapped().size());
        return EXIT_CLEAN;
    }

    private static DocumentReport auditFile(
            CdaXmlParser parser, Path file, XsdValidator xsdValidator,
            SchematronValidator schValidator, TerminologyChecker txChecker) {
        String label = file.toString().replace('\\', '/');
        try {
            ParsedDocument parsed = parser.parse(file);
            var extraFindings = new ArrayList<Finding>();
            if (xsdValidator != null) {
                extraFindings.addAll(xsdValidator.validate(file));
            }
            if (schValidator != null) {
                extraFindings.addAll(schValidator.validate(file));
            }
            return CdaAuditor.audit(label, parsed, txChecker, extraFindings);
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
