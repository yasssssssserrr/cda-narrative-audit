# cda-narrative-audit

[![CI](https://github.com/yasssssssserrr/cda-narrative-audit/actions/workflows/ci.yml/badge.svg)](https://github.com/yasssssssserrr/cda-narrative-audit/actions/workflows/ci.yml)

Offline CLI that audits narrative-to-entry integrity in HL7 CDA R2 XML documents (C-CDA R2.1, Austrian ELGA, and other CDA realms), outputs CI-ready reports (console, JSON, SARIF 2.1.0, Markdown), and optionally maps C-CDA R2.1 CCD documents to a FHIR R4 transaction `Bundle` with deterministic `urn:uuid` IDs, `Provenance`, and an explicit **loss report**.

In a CDA document, human-readable text lives in `<section><text>` and machine-readable clinical statements live in `<section><entry>`. Entries link back to the narrative with `<text><reference value="#id"/></text>` and `<originalText><reference value="#id"/></originalText>`. When those pointers drift or break, coded data can no longer be traced to what the clinician read.

## Comparison with ONC SITE C-CDA Scorecard and Validator

The [ONC SITE C-CDA Scorecard](https://site.healthit.gov/c-cda/scorecard) (`onc-healthit/ccda-scorecard`) and Reference C-CDA Validator already check narrative links in US C-CDA R2.1 documents. Specifically, `scorecardConfig.xml` defines per-section narrative-link rules (`E4`, `M5`, `M7`, `I5`, `S7`, `V7`, `R6`, `A5`, `O2`: *"Each entry has to be linked to related narrative text"*), display-name checks against US vocabularies (`E3`, `M3`, `I3`, `S3`, `V3`, `R3`, `A3`, `O1`), and document-wide CDA identifier uniqueness (`C1`).

What `cda-narrative-audit` adds:

- **Realm-agnostic CDA R2 auditing:** Checks narrative-to-entry integrity on any `<ClinicalDocument xmlns="urn:hl7-org:v3">` (C-CDA R2.1, Austrian ELGA, German Arztbrief, Swiss CDA-CH, or custom sections) without hard-wiring US C-CDA section OIDs or VSAC vocabularies.
- **Offline, single-jar CI workflow:** Runs with zero runtime network access, no server process, deterministic exit codes (`0`/`1`/`2`), and native JSON, SARIF 2.1.0 (for GitHub Code Scanning), and Markdown (`$GITHUB_STEP_SUMMARY`) outputs.
- **Document-wide XML `ID` and narrative hygiene:** Flags duplicate XML `ID` attributes across the document, references missing `#` or pointing outside `section/text`, sections carrying entries with empty/missing `<text>`, missing `@displayName` without needing a terminology server, and unreferenced narrative `ID`s.

It does **not** replace the ONC Reference C-CDA Validator or Scorecard for XSD/Schematron validation, USCDI template conformance, or terminology verification (see [Limits](#limits)).

## Rules

Full specification citations and edge cases are documented in [docs/RULES.md](docs/RULES.md).

| Rule ID | Severity | Summary | Spec basis |
|---|---|---|---|
| [CDA-N001](docs/RULES.md#cda-n001) | `error` | Broken `#id` narrative reference (no matching `ID` in document) | CDA R2 §4.3.5; C-CDA R2.1 `SHALL` |
| [CDA-N002](docs/RULES.md#cda-n002) | `warning` | Entry `reference/@value` is missing/blank or lacks leading `#` | C-CDA R2.1 `SHALL`; base CDA R2 allows `TEL` URI |
| [CDA-N003](docs/RULES.md#cda-n003) | `error` | Entry `#id` points to an `ID` outside `<section><text>` | CDA R2 §4.3.5, §4.3.5.6 |
| [CDA-N004](docs/RULES.md#cda-n004) | `error` | Duplicate `ID` attribute value in the same document | W3C XML 1.0 §3.3.1 (`xs:ID`); CDA R2 schema |
| [CDA-N005](docs/RULES.md#cda-n005) | `info` | Narrative element with `ID` not referenced by any entry | Heuristic (informational) |
| [CDA-N006](docs/RULES.md#cda-n006) | `info` | Coded leaf entry statement with no narrative reference | CDA R2 §4.3.5 (`MAY`); C-CDA R2.1 (`SHOULD` on select templates) |
| [CDA-N007](docs/RULES.md#cda-n007) | `warning` | Coded element with `@code` and `codeSystem`/`codeSystemName` missing `@displayName` (respects `@nullFlavor`) | Heuristic / C-CDA & ELGA best practice |
| [CDA-N008](docs/RULES.md#cda-n008) | `error` | Section has `<entry>` elements but missing or empty `<text>` | CDA R2 §1.2.2, §4.3.5; C-CDA R2.1 & ELGA `1..1 text` |
| [CDA-N009](docs/RULES.md#cda-n009) | `warning` | Coded `originalText/reference` shares zero clinical terms with `@displayName` (English/unspecified docs) | Heuristic (lexical mismatch detection) |
| [CDA-N010](docs/RULES.md#cda-n010) | `warning` | Entry `#id` resolves to a narrative element in a different `<section>` | Heuristic / C-CDA alignment best practice |
| [CDA-T001](docs/RULES.md#cda-t001) | `warning` | Code violates offline syntax or check digit (LOINC Luhn, SNOMED Verhoeff, ICD-10, ATC, RxNorm, CVX) | Published terminology syntax & check-digit specs |
| [CDA-T002](docs/RULES.md#cda-t002) | `error` | Code rejected by configured `--terminology` file or `--tx-server` | Opt-in terminology validation |
| [CDA-T003](docs/RULES.md#cda-t003) | `warning` | `@displayName` differs from preferred term in configured terminology source | Opt-in terminology validation |
| [CDA-T004](docs/RULES.md#cda-t004) | `info` | Code system unavailable / not checked by configured terminology source | Explicit transparency rule |
| [CDA-X001](docs/RULES.md#cda-x001) | `error` | Structural violation reported by user-supplied `--xsd <schema.xsd>` | W3C XSD 1.0 (opt-in) |
| [CDA-S001](docs/RULES.md#cda-s001) | `error` | Schematron `role="error"` assertion/report failure (`--schematron <rules.sch>`) | ISO Schematron (opt-in) |
| [CDA-S002](docs/RULES.md#cda-s002) | `warning` | Schematron `role="warning"` assertion/report failure (`--schematron <rules.sch>`) | ISO Schematron (opt-in) |
| [CDA-P001](docs/RULES.md#cda-p001) | `error` | Malformed XML, disallowed DTD/XXE, file > 10 MiB, or non-CDA root | CDA R2 §4.2; OWASP XXE Prevention |

### Score formula

Each parsed CDA document gets a `0` to `100` integrity score with no hidden weights:

```text
score = max(0, 100 - 15 * errors - 5 * warnings)
```

`info` findings subtract `0`. Unparseable or non-CDA files (`CDA-P001`) score `0`.

**Why `0/100` does not necessarily mean an invalid CDA:** The score is a linear heuristic (`7+` errors or `20+` warnings floor at `0`), whereas CLI pass/fail is determined independently by `--fail-on` (default `error`). A spec-valid document with `0` errors still `PASS`es at `--fail-on error` even if it accumulates 20+ warnings (for example `onc-cures-summary-of-care.xml` with 26 warnings and `onc-cures-inpatient-ccd.xml` with 30 warnings, mostly `CDA-N007` coded entries lacking `originalText/reference`).

## Build and run

Requires Java 17.

```bash
./mvnw -B package
```

Audit one or more files or folders (folders are searched recursively for `.xml` files):

```bash
java -jar target/cda-narrative-audit-1.0.0.jar audit samples/synthetic \
  --json target/demo.json \
  --sarif target/demo.sarif \
  --markdown target/demo.md
```

### Flags

| Flag | Description |
|---|---|
| `--json <file>` | Write stable JSON report (`schemaVersion: "1.0"`) |
| `--sarif <file>` | Write SARIF 2.1.0 report for GitHub Code Scanning |
| `--markdown <file>` | Write Markdown summary table and collapsible findings list (HTML-escaped) |
| `--html <file>` | Write a self-contained, zero-CDN interactive HTML audit report with severity filters (HTML-escaped) |
| `--xsd <schema.xsd>` | Optional: validate against a locally stored CDA R2 / C-CDA / ELGA XML Schema (`CDA-X001`) |
| `--schematron <rules.sch>` | Optional: validate against ISO Schematron rules (e.g. `samples/schematron/cda-r2-core.sch`; `CDA-S001`/`CDA-S002`) |
| `--terminology <codes.json>` | Optional: validate code existence & `@displayName` offline against a local JSON dictionary (`CDA-T002`–`T004`) |
| `--tx-server <url>` | Optional (also `CDA_TX_SERVER`, off by default): validate codes against a FHIR R4 `CodeSystem/$validate-code` server |
| `--fail-on error\|warning` | Minimum severity that triggers exit code `1` (default: `error`) |

### Exit codes

| Code | Meaning |
|---|---|
| `0` | Clean — no findings at or above `--fail-on` |
| `1` | Findings at or above `--fail-on` (including `CDA-P001` parse failures in a batch) |
| `2` | Usage error (bad flags, missing input path, folder with no `.xml` files) or I/O error writing reports |

One corrupt, non-CDA, or oversized file inside a folder does not stop the run: it is recorded as `CDA-P001` with score `0`, and auditing continues on the remaining files.

## Example report

Actual output from running the packaged jar on `samples/synthetic`:

```text
FAIL samples/synthetic/broken-cda.xml (score 45/100; 3 error(s), 2 warning(s), 3 info)
  [CDA-N004 error] (line 15, /ClinicalDocument/component[1]/structuredBody/component[1]/section/text/paragraph[1]/content[2]) Duplicate ID 'prob1' (first defined at line 14, /ClinicalDocument/component[1]/structuredBody/component[1]/section/text/paragraph[1]/content[1]) [docs/RULES.md#cda-n004]
  [CDA-N001 error] (line 22, /ClinicalDocument/component[1]/structuredBody/component[1]/section/entry[1]/observation/text/reference) Broken narrative reference '#missing-id': no element with ID='missing-id' in document [docs/RULES.md#cda-n001]
  [CDA-N008 error] (line 31, /ClinicalDocument/component[1]/structuredBody/component[2]/section) Section has 1 entry element(s) but empty <text> narrative block [docs/RULES.md#cda-n008]
PASS samples/synthetic/clean-cda.xml (score 100/100; 0 error(s), 0 warning(s), 0 info)
PASS samples/synthetic/elga-eimpfpass-synthetic.xml (score 100/100; 0 error(s), 0 warning(s), 0 info)
3 file(s), 2 passed, 1 failed (3 error(s), 2 warning(s), 3 info)
```

Excerpt of the JSON report (`schemaVersion: "1.0"`):

```json
{
  "schemaVersion": "1.0",
  "tool": {
    "name": "cda-narrative-audit",
    "version": "1.0.0"
  },
  "summary": {
    "files": 3,
    "passed": 2,
    "failed": 1,
    "failOn": "error",
    "errors": 3,
    "warnings": 2,
    "info": 3
  },
  "documents": [
    {
      "file": "samples/synthetic/broken-cda.xml",
      "documentId": "2.16.840.1.113883.19.5.99999.1^synthetic-broken-001",
      "passed": false,
      "score": 45,
      "countsBySeverity": { "error": 3, "warning": 2, "info": 3 },
      "countsByRule": {
        "CDA-N001": 1,
        "CDA-N002": 1,
        "CDA-N004": 1,
        "CDA-N005": 2,
        "CDA-N006": 1,
        "CDA-N007": 1,
        "CDA-N008": 1
      },
      "findings": [
        {
          "ruleId": "CDA-N001",
          "severity": "error",
          "xpath": "/ClinicalDocument/component[1]/structuredBody/component[1]/section/entry[1]/observation/text/reference",
          "line": 22,
          "message": "Broken narrative reference '#missing-id': no element with ID='missing-id' in document",
          "docUrl": "https://github.com/yasssssssserrr/cda-narrative-audit/blob/main/docs/RULES.md#cda-n001"
        }
      ]
    }
  ]
}
```

### In GitHub Actions

```yaml
- run: ./mvnw -B -DskipTests package
- run: java -jar target/cda-narrative-audit-1.0.0.jar audit path/to/cda --sarif cda.sarif --markdown summary.md
- run: cat summary.md >> "$GITHUB_STEP_SUMMARY"
  if: ${{ !cancelled() }}
- uses: github/codeql-action/upload-sarif@v4
  if: ${{ !cancelled() }}
  with:
    sarif_file: cda.sarif
```

## Mapping CDA Clinical Summaries to FHIR R4 (`map`)

In addition to auditing narrative links, the CLI maps **C-CDA R2.1 CCD**, **Care Plan**, and **Austrian ELGA / CDA R2** clinical summary sections into a **FHIR R4 transaction `Bundle`** covering **15 clinical sections + Patient + Provenance** (`Patient`, `Condition`, `AllergyIntolerance`, `MedicationStatement`, `Immunization`, `Observation` [vital-signs, laboratory, social-history, exam], `Procedure`, `Encounter`, `FamilyMemberHistory`, `Goal`, `CarePlan`, and `Provenance` pointing to `ClinicalDocument.id`) with deterministic RFC 4122 UUID v5 `urn:uuid` identifiers and an explicit **loss report** (`summary.lossless: false`). Details are in [docs/MAPPING.md](docs/MAPPING.md).

### Comparison with Microsoft FHIR-Converter and HL7Austria/CDA2FHIR

- **[Microsoft FHIR-Converter](https://github.com/microsoft/FHIR-Converter)** uses Shopify Liquid templates on .NET (containerized REST API and v5.x CLI) with broad C-CDA, HL7v2, and JSON template libraries plus a post-processor that merges resources. It produces FHIR Bundles directly, without emitting a structured per-element loss ledger explaining which CDA sections, entries, or fields were silently dropped and why.
- **[HL7Austria/CDA2FHIR](https://github.com/HL7Austria/CDA2FHIR)** defines FHIR Mapping Language (FML) maps compiled via MaLaC-HD into a standalone Python module (`CdaToFhirBundle.4.py`). Its branches target Austrian ELGA e-Impfpass → Austrian Patient Summary (APS) and ELGA / MyHealth@EU CDA Laboratory Report → Laboratory Result Report (LRR) document Bundles, validated against national/EU FHIR IGs.

Why this mapper is worth having alongside those projects:

- **Explicit loss ledger:** Every run emits a machine-readable JSON, Markdown, and/or interactive HTML loss report listing every mapped element and every unmapped header, section, `nullFlavor` entry, or sub-element with its CDA XPath and concrete skip reason. Silent data loss is surfaced instead of hidden.
- **Deterministic IDs and source provenance:** Every resource gets a repeatable `urn:uuid` derived from `ClinicalDocument.id` and the CDA element ID/XPath, and a `Provenance` resource ties all generated resources back to `ClinicalDocument.id`.
- **Single offline JVM CLI:** Runs in the same hardened zero-network Java 17 jar as `audit` — useful as a transparent, auditable CDA→FHIR reference step before deciding whether to adopt a full template engine (`FHIR-Converter`) or national FML IG maps (`HL7Austria/CDA2FHIR`).

It does **not** claim lossless conversion; unmapped sections (Encounters, Social History, Family History, Functional Status, Advance Directives, Treatment Plan, Payers) are always listed explicitly in the loss report.

### Run `map`

```bash
java -jar target/cda-narrative-audit-1.0.0.jar map samples/corpus/hl7-ccda-r21-ccd.xml \
  --out target/ccd-bundle.json \
  --loss-report target/ccd-loss.json \
  --loss-markdown target/ccd-loss.md \
  --loss-html target/ccd-loss.html
```

Actual output on the CC0 HL7 C-CDA R2.1 CCD example:

```text
MAPPED samples/corpus/hl7-ccda-r21-ccd.xml -> target/ccd-bundle.json ({Patient=1, AllergyIntolerance=3, Encounter=1, FamilyMemberHistory=1, Immunization=5, MedicationStatement=2, CarePlan=1, Condition=4, Procedure=3, Observation=17, Provenance=1})
Loss report (lossy): 39 mapped item(s), 84 unmapped/dropped item(s)
```

Exit codes for `map`: `0` mapped cleanly, `1` invalid/disallowed/non-CDA input, `2` usage or I/O error.

## Security

- XML is parsed with streaming StAX (`XMLInputFactory`) with `SUPPORT_DTD=false`, `IS_SUPPORTING_EXTERNAL_ENTITIES=false`, `ACCESS_EXTERNAL_DTD=""`, `ACCESS_EXTERNAL_SCHEMA=""`, and explicit rejection of any `DTD` event (blocking XXE and DTD expansion bombs).
- Input files and streams are capped at 10 MiB (`CdaXmlParser.DEFAULT_MAX_BYTES`).
- No network access at runtime.
- Markdown reports escape HTML characters from XML attribute values before rendering.

## Tests and corpus

```bash
./mvnw -B verify
```

Runs 42 JUnit 5 tests covering every audit rule (`CDA-N001`–`CDA-N010`, `CDA-T001`–`CDA-T004`, `CDA-X001`, `CDA-S001`–`CDA-S002`, `CDA-P001`), XXE and DTD bombs, a >10 MiB file, non-CDA inputs, a 5,000-entry multi-megabyte streaming benchmark, opt-in XSD and ISO Schematron validation (`samples/schematron/cda-r2-core.sch`), local JSON and stub FHIR `$validate-code` terminology validation, CLI exit codes, HTML/Markdown XSS escaping, SARIF 2.1.0 validation against the bundled OASIS JSON Schema (`sarif-schema-2.1.0.json`), regression checks on ten CC0-1.0 public CDA documents plus synthetic ELGA/C-CDA baselines, and offline **HAPI FHIR R4 (`FhirInstanceValidator`)** validation of mapped transaction Bundles across all 15 clinical sections (with source entry IDs preserved in `resource.identifier`). Also verified manually by running `--tx-server https://tx.fhir.org/r4` against `samples/synthetic/clean-cda.xml` (exited `0`, catching `CDA-T003` display-name differences on LOINC `34133-9` and `11450-4` while validating SNOMED CT and `v3-Confidentiality`). JaCoCo enforces >= 80% line coverage in `verify`.

Corpus provenance and licenses are documented in [docs/CORPUS.md](docs/CORPUS.md).

## Limits

- **No bundled HL7 XSDs or Schematron:** HL7's official CDA R2 XSDs are HL7-copyrighted and C-CDA Schematron bundles are large XSLT suites, so neither is vendored here. Pass your own local schema with `--xsd <schema.xsd>` for XSD validation, or use the [ONC Reference C-CDA Validator](https://site.healthit.gov/c-cda/validator) (US C-CDA) / ELGA Schematron validators (Austria) for full Schematron template conformance.
- **No bundled licensed terminologies:** By default (offline), `CDA-T001` checks LOINC Luhn check digits, SNOMED CT Verhoeff check digits, and ICD-10/ATC/RxNorm/CVX syntax. For code existence and display-name verification, pass `--terminology <codes.json>` (offline) or opt in to `--tx-server <url>` (off by default because it sends codes to that server); any unchecked code system is reported explicitly via `CDA-T004`.
- **Lossy FHIR mapping scope:** `cda-audit map` maps 15 core clinical sections (`Problems`, `Allergies`, `Medications`, `Immunizations`, `Vital Signs`, `Results`, `Procedures`, `Encounters`, `Social History`, `Family History`, `Plan of Treatment`, `Health Concerns`, `Goals`, `Interventions`, `Health Status Evaluations/Outcomes`) plus `Patient` and `Provenance`. Remaining sections (Advance Directives, Functional Status, Medical Equipment, Insurance Providers, etc.) and unmapped sub-elements are explicitly listed in the loss report.
- **Lexical mismatch check is not clinical NLP:** `CDA-N009` catches obvious English narrative-to-displayName drift (such as `"Colonic polypectomy"` linked to `"Placement of stent"` in the HL7 CCD sample), skips non-English documents such as `de-AT` ELGA, and does not understand synonyms or clinical equivalence (for example `"MI"` vs `"Myocardial infarction"`).
- **Test corpus size:** Verified on ten CC0-1.0 public C-CDA R2.1 documents (CCD, Inpatient CCD, Care Plan, Consultation Note, Discharge Summary, History and Physical, Progress Note, Referral Note, Summary of Care, Transfer Summary), a synthetic 5,000-entry multi-megabyte streaming benchmark, and a synthetic Austrian ELGA immunization fixture. Not tested against live hospital CDA archives.

## License

Code: MIT, see [LICENSE](LICENSE). Corpus file licenses are listed in [docs/CORPUS.md](docs/CORPUS.md).
