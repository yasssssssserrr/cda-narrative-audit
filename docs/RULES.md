# Audit Rules

Every finding carries a stable rule ID, a severity (`error`, `warning`, or `info`), the element's XPath and 1-based XML line number, and a link to its section below.

Rules grounded in normative XML/CDA constraints are labeled `error`. Best-practice checks and heuristics that base CDA R2 does not mandate are labeled `warning` or `info`.

## Scoring formula

Each parsed CDA document receives a score from `0` to `100`:

```text
score = max(0, 100 - 15 * errors - 5 * warnings)
```

- `info` findings do not deduct points.
- Inputs that cannot be parsed as HL7 CDA (`CDA-P001`) score `0`.

---

## CDA-N001

- **Name:** `BrokenNarrativeReference`
- **Severity:** `error`
- **What it checks:** Inside an `<entry>`, a `<text><reference value="#x"/>` or `<originalText><reference value="#x"/>` (excluding external attachments under `<externalDocument>`, `<externalAct>`, `<externalObservation>`, or `<externalProcedure>`) uses a fragment `#x` where no element in the same document carries `ID="x"` (exact case-sensitive match), or uses an empty fragment `#`.
- **Spec basis:** HL7 CDA R2 (ISO/HL7 27932) §4.3.5 (Narrative Block) defines linking structured entries to narrative elements via URI fragment references (`#ID`) matching an XML `ID` attribute. C-CDA R2.1 entry templates constrain `reference/@value` beginning with `#` to point to a corresponding narrative element (`SHALL`). A dangling `#id` cannot be resolved by any CDA viewer or downstream consumer.

## CDA-N002

- **Name:** `NonFragmentReference`
- **Severity:** `warning`
- **What it checks:** Inside an `<entry>`, a `<text><reference .../>` or `<originalText><reference .../>` (excluding external references such as `externalDocument/text/reference`) has a missing/blank `@value` or a `@value` that does not begin with `#` (for example `value="prob1"` instead of `value="#prob1"`).
- **Spec basis:** C-CDA R2.1 requires narrative references to begin with `#` (`SHALL begin with a '#'`). Base HL7 CDA R2 types `ED.reference` as `TEL` (a general URI), so a non-fragment URI is technically schema-valid outside C-CDA narrative constraints. Because `cda-narrative-audit` is realm-agnostic, this rule is a `warning` rather than an `error`.

## CDA-N003

- **Name:** `ReferenceOutsideNarrative`
- **Severity:** `error`
- **What it checks:** Inside an `<entry>`, a `<text><reference value="#x"/>` or `<originalText><reference value="#x"/>` points to an `ID="x"` that exists in the document, but only outside any `<section><text>` narrative block (for example on `<observationMedia ID="img1">` or `<section ID="sec1">`).
- **Spec basis:** HL7 CDA R2 §4.3.5 defines entry `text/reference` and `originalText/reference` pointers to reference human-readable `StrucDoc.*` narrative content inside `section/text`. IDs on `observationMedia` or `regionOfInterest` are intended for `<renderMultiMedia referencedObject="..."/>` (§4.3.5.6), not entry narrative references.

## CDA-N004

- **Name:** `DuplicateId`
- **Severity:** `error`
- **What it checks:** Two or more elements anywhere in the same document carry the exact same `ID` attribute value.
- **Spec basis:** W3C XML 1.0 §3.3.1 (Validity constraint: ID) and HL7 CDA R2 Narrative Block schema (`NarrativeBlock.xsd`), which types `ID` as `xs:ID`. Values of type `xs:ID` must be unique across the entire XML document; duplicates make `#id` resolution ambiguous and fail XSD validation.

## CDA-N005

- **Name:** `UnreferencedNarrativeId`
- **Severity:** `info`
- **What it checks:** An element inside `<section><text>` carries an `ID` attribute that no entry `#id` pointer references.
- **Spec basis:** Heuristic (informational only, not required by CDA R2 or C-CDA R2.1). Many valid CDA documents place `ID` attributes on table cells, headings, or footnote targets for stylesheet styling or `linkHtml` navigation without referencing them from entries. Reported at `info` level and never deducted from the score.

## CDA-N006

- **Name:** `UnlinkedCodedEntry`
- **Severity:** `info`
- **What it checks:** A leaf clinical statement inside `<entry>` (`observation`, `procedure`, `substanceAdministration`, `supply`, `act`, or `encounter` without nested clinical statements and without `@nullFlavor`) carries at least one non-`nullFlavor` coded element (`@code` with `@codeSystem` or `@codeSystemName`) but has neither a `<text><reference .../>` nor an `<originalText><reference .../>` linking it to the narrative. Wrapper acts that contain nested clinical statements (such as Problem Concern Act or Allergy Concern Act) are not flagged when they delegate clinical detail to child observations.
- **Spec basis:** Base HL7 CDA R2 §4.3.5 makes narrative linking optional (`MAY`). C-CDA R2.1 recommends (`SHOULD`) `text/reference` or `originalText/reference` on many clinical statement templates (such as Problem Observation, Allergy Observation, and Medication Activity), rather than imposing a universal `SHALL` across every coded element. Reported at `info` level so it highlights unlinked entries without failing valid documents.

## CDA-N007

- **Name:** `MissingDisplayName`
- **Severity:** `warning`
- **What it checks:** A coded CDA element has a non-blank `@code` and at least one of `@codeSystem` or `@codeSystemName`, does not carry `@nullFlavor`, and has a missing or blank `@displayName`. Elements of HL7 datatype `CS` (such as `<statusCode code="completed"/>`) have no `codeSystem`/`codeSystemName` and are excluded.
- **Spec basis:** Heuristic / best-practice recommendation. HL7 V3 Data Types R1 (`CD`, `CE`, `CV`) defines `displayName` as optional (`0..1`), while C-CDA R2.1 and national guides such as ELGA recommend populating `@displayName` for human review and auditability. Elements carrying `@nullFlavor` are skipped.

## CDA-N008

- **Name:** `EmptyOrMissingSectionText`
- **Severity:** `error`
- **What it checks:** A `<section>` contains one or more direct `<entry>` elements, but either has no `<text>` child or its `<text>` contains only whitespace and no `<renderMultiMedia>` element.
- **Spec basis:** HL7 CDA R2 §1.2.2 (Human Readability) and §4.3.5 establish that a CDA document's attested clinical content must be human-readable in `section/text`, with entries representing machine-processable encodings of that narrative. C-CDA R2.1 clinical section templates and ELGA implementation guides constrain `section/text` to `1..1` (`SHALL`). Note: base CDA R2 XSD alone declares `Section.text` with `minOccurs="0"`, so a section without entries is not flagged here.

## CDA-N009

- **Name:** `NarrativeCodeTextMismatch`
- **Severity:** `warning`
- **What it checks:** On an English or unspecified-language CDA document, a coded element with a non-blank `@displayName` and a direct `<originalText><reference value="#id"/></originalText>` points to a short narrative fragment (`<= 160` characters) that shares zero clinical tokens (case-insensitive, stopword-filtered, simple plural and prefix-stem aware) with `@displayName`. Non-English documents (for example `languageCode="de-AT"` in Austrian ELGA) are skipped because local-language narratives legitimately pair with English international code display names.
- **Spec basis:** Heuristic (not a normative CDA R2 constraint, hence `warning`). Catches obvious pointer drift such as linking a stent-placement code to a `"Colonic polypectomy"` narrative anchor without claiming full clinical NLP understanding.

## CDA-N010

- **Name:** `CrossSectionReference`
- **Severity:** `warning`
- **What it checks:** An entry's `<text><reference value="#id"/>` or `<originalText><reference value="#id"/>` resolves to a narrative `ID` located in a **different `<section>`** than the entry itself.
- **Spec basis:** Heuristic / C-CDA R2.1 best practice (entries normally reference narrative text inside the same section; cross-section pointers frequently indicate copy-paste drift, such as a Medical Equipment entry pointing to a Procedures anchor). Reported as `warning` for human review.

## CDA-T001

- **Name:** `InvalidCodeSyntax`
- **Severity:** `warning`
- **What it checks:** Offline mathematical syntax and check-digit validation on coded elements (respecting `@nullFlavor`) for six standard healthcare code systems:
  - **LOINC** (`2.16.840.1.113883.6.1`): `<digits>-<checkDigit>` verified with the ISO 7064 Mod 10,2 (Luhn) check digit (`LA`/`LP`/`LL` part codes allowed).
  - **SNOMED CT** (`2.16.840.1.113883.6.96`): 6–18 digits verified with the Verhoeff check-digit algorithm.
  - **ICD-10-CM / ICD-10-WHO / ICD-10-GM** (`2.16.840.1.113883.6.90`, `2.16.840.1.113883.6.3`, `1.2.276.0.76.5.409`): standard category/subcategory syntax.
  - **WHO ATC** (`2.16.840.1.113883.6.73`): 7-character hierarchical ATC syntax.
  - **RxNorm** (`2.16.840.1.113883.6.88`): numeric RxCUI syntax.
  - **CVX** (`2.16.840.1.113883.12.292`): 1–4 digit vaccine code syntax.
- **Spec basis:** Published identifier syntax and check-digit specifications of LOINC, SNOMED International, WHO ICD-10/ATC, NLM RxNorm, and CDC CVX. Catches cross-system mistakes (for example a LOINC code placed under the SNOMED CT OID) and typos offline without requiring a licensed terminology database; a syntactically valid code that does not exist in a release still passes.

## CDA-T002

- **Name:** `UnknownTerminologyCode`
- **Severity:** `error`
- **What it checks:** Only active when `--terminology <file.json>` or `--tx-server <url>` is configured. Emitted when a coded element's `@code` is rejected as unknown by the configured local terminology dictionary or FHIR R4 `CodeSystem/$validate-code` server.
- **Spec basis:** Configured terminology validation (opt-in; never sends codes over the network unless `--tx-server` is explicitly passed).

## CDA-T003

- **Name:** `DisplayNameMismatch`
- **Severity:** `warning`
- **What it checks:** Only active when `--terminology <file.json>` or `--tx-server <url>` is configured. Emitted when `@code` exists, `@displayName` is present, and `@displayName` differs (case-insensitively) from the preferred display returned by the terminology source.
- **Spec basis:** HL7 CDA R2 / C-CDA R2.1 display-name alignment best practice.

## CDA-T004

- **Name:** `TerminologyNotChecked`
- **Severity:** `info`
- **What it checks:** Only active when `--terminology <file.json>` or `--tx-server <url>` is configured. Emitted once per unchecked code system per document when the configured source does not contain that code system or is unreachable, so unchecked codes are never silently treated as verified.
- **Spec basis:** Explicit transparency rule.

## CDA-X001

- **Name:** `XsdValidationError`
- **Severity:** `error`
- **What it checks:** Only active when `--xsd <schema.xsd>` is passed. Validates the document against the user-supplied XML Schema (for example a locally licensed CDA R2, C-CDA SDTC, or ELGA XSD) with `FEATURE_SECURE_PROCESSING` enabled and remote schema fetching blocked.
- **Spec basis:** W3C XML Schema 1.0 / user-supplied CDA XSD.

## CDA-S001

- **Name:** `SchematronError`
- **Severity:** `error`
- **What it checks:** Only active when `--schematron <rules.sch>` is passed. Evaluates ISO Schematron `<rule context="..."><assert>` / `<report>` constraints with `role="error"` (or default role) using hardened JDK XPath.
- **Spec basis:** ISO/IEC 19757-3 (Schematron) XPath constraints.

## CDA-S002

- **Name:** `SchematronWarning`
- **Severity:** `warning`
- **What it checks:** Only active when `--schematron <rules.sch>` is passed. Evaluates ISO Schematron constraints marked with `role="warning"` / `warn` / `info` / `should`.
- **Spec basis:** ISO/IEC 19757-3 (Schematron) advisory constraints.

## CDA-P001

- **Name:** `InvalidCdaInput`
- **Severity:** `error`
- **What it checks:** The input file could not be parsed safely as an HL7 CDA R2 document: malformed XML, a disallowed `<!DOCTYPE ...>` / DTD declaration (XXE protection), file size exceeding the 10 MiB limit, I/O error reading the file, or a root element other than `<ClinicalDocument xmlns="urn:hl7-org:v3">`.
- **Spec basis:** HL7 CDA R2 §4.2 (`ClinicalDocument` root element in namespace `urn:hl7-org:v3`) and defensive XML parsing (OWASP XXE Prevention). When auditing a folder, a `CDA-P001` failure is recorded for that file without aborting the remaining files.
