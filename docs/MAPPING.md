# CDA to FHIR R4 Mapping (`cda-audit map`)

> This conversion is **lossy**. CDA documents carry narrative structure, template metadata, and clinical sections that do not have a lossless 1:1 representation in FHIR R4. Every run can emit a structured **loss report** (`--loss-report`, `--loss-markdown`, `--loss-html`) listing every mapped and unmapped element and why it was dropped.

## Scope

Target documents: **HL7 C-CDA R2.1 Continuity of Care Document (CCD)** and **Austrian ELGA / CDA R2** documents using standard LOINC clinical section codes.

Output: a **FHIR R4 `Bundle`** with `type = "transaction"` (`POST` entries).

| CDA source | LOINC / Path | FHIR R4 resource | Key fields mapped |
|---|---|---|---|
| Patient header | `/ClinicalDocument/recordTarget/patientRole` | `Patient` | `identifier`, `name`, `gender`, `birthDate`, `telecom`, `address` |
| Problems section | LOINC `11450-4` | `Condition` | `clinicalStatus`, `verificationStatus`, `category` (`problem-list-item`), `code` (+ resolved `#ref` text), `subject`, `onsetDateTime`, `abatementDateTime` |
| Allergies section | LOINC `48765-2` | `AllergyIntolerance` | `clinicalStatus`, `verificationStatus`, `type`, `category`, `code` (substance + `#ref` text), `patient`, `onsetDateTime`, `reaction` (`manifestation`, `severity`) |
| Medications section | LOINC `10160-0` | `MedicationStatement` | `status`, `medicationCodeableConcept` (+ `#ref` text), `subject`, `effectivePeriod` / `effectiveDateTime`, `dosage` (`text`, `route`, numeric `doseQuantity`) |
| Immunizations section | LOINC `11369-6` | `Immunization` | `status`, `vaccineCode` (+ `#ref` text; supports CVX & ATC), `patient`, `occurrenceDateTime`/`occurrenceString`, `lotNumber`, `route`, `doseQuantity` |
| Vital Signs section | LOINC `8716-3` | `Observation` | `status`, `category` (`vital-signs`), `code`, `subject`, `effectiveDateTime`, `valueQuantity`/`valueString`, `interpretation` |
| Results / Labs section | LOINC `30954-2` | `Observation` | `status`, `category` (`laboratory`), `code`, `subject`, `effectiveDateTime`, `valueQuantity`/`valueCodeableConcept`/`valueString`, `interpretation`, `referenceRange` |
| Procedures section | LOINC `47519-4` | `Procedure` | `status`, `code` (+ `#ref` text), `subject`, `performedDateTime`/`performedPeriod`, `bodySite` |
| Encounters section | LOINC `46240-8` | `Encounter` | `status`, `class` (`AMB`), `type` (+ `#ref` text), `subject`, `period` |
| Social History section | LOINC `29762-2` | `Observation` | `status`, `category` (`social-history`), `code`, `subject`, `effectiveDateTime`, `valueCodeableConcept`/`valueQuantity`/`valueString` |
| Family History section | LOINC `10157-6` | `FamilyMemberHistory` | `status`, `patient`, `relationship`, `condition[].code` |
| Plan of Treatment / Care Plan | LOINC `18776-5` | `CarePlan` | `status` (`active`), `intent` (`plan`), `title`, `subject`, `activity[].detail` (`code`, `status`) |
| Document provenance | `/ClinicalDocument/id`, `/ClinicalDocument/effectiveTime`, `/ClinicalDocument/author` | `Provenance` | `target[]` (all mapped clinical resources), `recorded`, `agent[]` (CDA authors + assembler), `entity[0]` (`role = "source"`, `what.identifier` = `ClinicalDocument.id`) |

## Deterministic `urn:uuid` identifiers

Every entry's `fullUrl` and internal resource references use RFC 4122 UUID v5 (`SHA-1`) derived from:

```text
de.ibourk.cda.map:<ClinicalDocument.id>|<ResourceType>|<CDA element id or XPath>
```

If two CDA entries collide on the same `<id>` (a known defect in some real-world C-CDA files), a deterministic suffix (`#2`, `#3`, ...) is appended so every `Bundle.entry.fullUrl` remains unique. Re-running `map` on the same CDA document produces a byte-for-byte identical transaction `Bundle`.

## Loss report

Every run produces a `LossReport` (`schemaVersion: "1.0"`, `summary.lossless: false`) renderable as JSON (`--loss-report`), Markdown (`--loss-markdown`), or a self-contained offline HTML report (`--loss-html`) with a coverage progress bar and two explicit lists:

- **`mapped`**: each CDA element mapped (`cdaXpath`, `cdaElement`, `fhirResourceType`, `fhirFullUrl`).
- **`unmapped`**: each CDA header element, patient demographic field, out-of-scope clinical section (such as Encounters, Social History, Family History, Functional Status, Advance Directives, Treatment Plan, Payers), skipped `nullFlavor`/uncoded entry, and unmapped entry sub-element (`author`, `performer`, `precondition`, nested `entryRelationship`) with its `cdaXpath` and explicit `reason`.

## Validation with HAPI FHIR R4

`CdaToFhirMapperTest` validates generated transaction Bundles offline against the HAPI FHIR R4 `FhirInstanceValidator` (with `DefaultProfileValidationSupport`, `CommonCodeSystemsTerminologyService`, `InMemoryTerminologyServerValidationSupport`, and `UnknownCodeSystemWarningValidationSupport` so unbundled external code systems such as SNOMED CT, LOINC, RxNorm, CVX, and ATC produce warnings while all FHIR R4 structural profiles, cardinalities, invariants such as `con-3`/`con-4`/`ait-1`/`bdl-*`, and core ValueSet bindings are enforced as errors). Zero validation errors are required on:

- `samples/corpus/hl7-ccda-r21-ccd.xml` (39 resources: 1 Patient, 3 AllergyIntolerance, 1 Encounter, 1 FamilyMemberHistory, 5 Immunization, 2 MedicationStatement, 1 CarePlan, 4 Condition, 3 Procedure, 17 Observation, 1 Provenance)
- `samples/corpus/onc-cures-summary-of-care.xml` (all mapped clinical sections, 0 errors)
- `samples/synthetic/elga-eimpfpass-synthetic.xml` (Austrian ELGA e-Impfpass: 1 Patient, 1 Immunization, 1 Provenance, 0 errors)
- Synthetic CCD covering edge cases (`nullFlavor` skipping, resolved conditions, reactions with severity, dosages, and unmapped sections).
