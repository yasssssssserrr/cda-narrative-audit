# Test Corpus & Licensing

No real patient documents are stored in this repository. Every file in `samples/` is either a verified **CC0-1.0** public example containing fictional patient data or a synthetic XML document written for this project.

Expected findings for all files below are asserted in [`CorpusRegressionTest.java`](../src/test/java/de/ibourk/cda/CorpusRegressionTest.java).

## Public corpus files (`samples/corpus/`)

| Local file | Source | License (verified) | Expected findings |
|---|---|---|---|
| `hl7-ccda-r21-ccd.xml` | [`HL7/C-CDA-Examples`](https://github.com/HL7/C-CDA-Examples/blob/master/Documents/CCD/CCD%201/CCD.XML) (`Documents/CCD/CCD 1/CCD.XML`) | **CC0-1.0 Universal** | 8 errors (`CDA-N001`: 8), 15 warnings (`CDA-N007`: 13, `CDA-N009`: 1, `CDA-N010`: 1), 68 info (`CDA-N005`: 28, `CDA-N006`: 40); score `0/100` |
| `hl7-ccda-r21-consultation-note.xml` | [`HL7/C-CDA-Examples`](https://github.com/HL7/C-CDA-Examples/blob/master/Documents/Consultation%20Note/Consultation_Note.xml) | **CC0-1.0 Universal** | 5 errors (`CDA-N001`: 5), 8 warnings (`CDA-N007`: 8), 55 info (`CDA-N005`: 22, `CDA-N006`: 33); score `0/100` |
| `hl7-ccda-r21-discharge-summary.xml` | [`HL7/C-CDA-Examples`](https://github.com/HL7/C-CDA-Examples/blob/master/Documents/Discharge%20Summary/Discharge_Summary.xml) | **CC0-1.0 Universal** | 0 errors, 20 warnings (`CDA-N002`: 1, `CDA-N007`: 17, `CDA-T001`: 2), 10 info (`CDA-N005`: 4, `CDA-N006`: 6); score `0/100` (`PASS` at `--fail-on error`) |
| `hl7-ccda-r21-progress-note.xml` | [`HL7/C-CDA-Examples`](https://github.com/HL7/C-CDA-Examples/blob/master/Documents/Progress%20Note/Progress_Note.xml) | **CC0-1.0 Universal** | 5 errors (`CDA-N001`: 5), 7 warnings (`CDA-N007`: 7), 45 info (`CDA-N005`: 22, `CDA-N006`: 23); score `0/100` |
| `hl7-ccda-r21-care-plan.xml` | [`HL7/C-CDA-Examples`](https://github.com/HL7/C-CDA-Examples/blob/master/Documents/Care%20Plan/Care_Plan.xml) | **CC0-1.0 Universal** | 0 errors, 3 warnings (`CDA-N007`: 2, `CDA-T001`: 1), 19 info (`CDA-N006`: 19); score `85/100` |
| `hl7-ccda-r21-history-and-physical.xml` | [`HL7/C-CDA-Examples`](https://github.com/HL7/C-CDA-Examples/blob/master/Documents/History%20and%20Physical/History_and_Physical.xml) | **CC0-1.0 Universal** | 0 errors, 16 warnings (`CDA-N007`: 10, `CDA-N009`: 6), 15 info (`CDA-N005`: 3, `CDA-N006`: 12); score `20/100` |
| `hl7-ccda-r21-transfer-summary.xml` | [`HL7/C-CDA-Examples`](https://github.com/HL7/C-CDA-Examples/blob/master/Documents/Transfer%20Summary/Transfer_Summary.xml) | **CC0-1.0 Universal** | 12 errors (`CDA-N001`: 12), 20 warnings (`CDA-N007`: 19, `CDA-T001`: 1), 91 info (`CDA-N005`: 25, `CDA-N006`: 66); score `0/100` |
| `onc-cures-summary-of-care.xml` | [`onc-healthit/2015-edition-cures-update-data`](https://github.com/onc-healthit/2015-edition-cures-update-data/blob/master/Security-tags-Summary-of-Care-receive-sample1.xml) | **CC0-1.0 Universal** | 0 errors, 26 warnings (`CDA-N007`: 23, `CDA-N009`: 1, `CDA-T001`: 2), 57 info (`CDA-N005`: 24, `CDA-N006`: 33); score `0/100` (`PASS` at `--fail-on error`) |
| `onc-cures-inpatient-ccd.xml` | [`onc-healthit/2015-edition-cures-update-data`](https://github.com/onc-healthit/2015-edition-cures-update-data/blob/master/Cures%20Update%20Receiver%20SUT%20Test%20Data/170.315_b1_ToC_Inp/170.315_b1_toc_inp_ccd_r21_sample1_v12.xml) | **CC0-1.0 Universal** | 0 errors, 30 warnings (`CDA-N007`: 26, `CDA-N009`: 3, `CDA-T001`: 1), 77 info (`CDA-N005`: 34, `CDA-N006`: 43); score `0/100` (`PASS` at `--fail-on error`) |
| `onc-cures-referral-note.xml` | [`onc-healthit/2015-edition-cures-update-data`](https://github.com/onc-healthit/2015-edition-cures-update-data/blob/master/Cures%20Update%20Receiver%20SUT%20Test%20Data/170.315_b1_ToC_Amb/170.315_b1_toc_amb_rn_r21_sample2_v11.xml) | **CC0-1.0 Universal** | 0 errors, 9 warnings (`CDA-N007`: 9), 13 info (`CDA-N005`: 4, `CDA-N006`: 9); score `55/100` (`PASS` at `--fail-on error`) |

### Notable real defects detected in official HL7 and ONC examples

- **Broken pointers (`CDA-N001`):** `hl7-ccda-r21-ccd.xml` (lines 693, 763, 803, 855, 873, 1334, 1409, 1473) references `#allergytype1`, `#allergyseverity1`, `#allergytype2`, `#reactionseverity2`, `#allergyseverity2`, `#immun2`, `#immun3`, and `#immun4` (line 1245 defines `ID="immi4"` instead of `immun4`). `hl7-ccda-r21-consultation-note.xml` and `hl7-ccda-r21-progress-note.xml` carry the same five broken Allergy pointers; `hl7-ccda-r21-transfer-summary.xml` carries 12 genuine broken pointers in the upstream HL7 example across Allergies (`#allergytype1`, `#allergyseverity1`, `#allergytype2`, `#reactionseverity2`, `#allergyseverity2`), Problems (`#problem2`), Immunizations (`#immun1`–`#immun4` vs narrative `ID="immi1"`–`ID="immi4"`), Procedures (`#Proc1` vs narrative `ID="Proc2"`), and Medical Equipment (`#Proc1`).
- **Care Plan document sections:** `hl7-ccda-r21-care-plan.xml` (`75310-3` Health Concerns, `61146-7` Goals, `62387-6` Interventions, `11383-7` Health Status Evaluations/Outcomes) maps to `Condition`, `Goal`, `CarePlan`, and `Observation` alongside `Patient` and `Provenance`, while unmapped sub-elements/entries (such as Priority Preference, Planned Coverage, and external `DOCCLIN` reference acts) are explicitly logged in the loss report.
- **Narrative-to-code mismatch (`CDA-N009`):** `hl7-ccda-r21-ccd.xml` line 1730 links `displayName="Placement of stent"` to `#Proc1` (`"Colonic polypectomy"`); `onc-cures-summary-of-care.xml` line 1245 links `displayName="Office outpatient visit"` to `#Encounter1` (`"Fever"`).
- **Code syntax / wrong codeSystem (`CDA-T001`):** `hl7-ccda-r21-discharge-summary.xml` puts LOINC code `54522-8` inside the SNOMED CT OID (line 1002) and placeholder `'C-CDAV2-DDN'` inside the LOINC OID (line 740); `onc-cures-summary-of-care.xml` puts invalid 5-digit code `'29308'` under the SNOMED CT OID (lines 1141, 1184).

## Austrian ELGA example documents (not copied)

The ELGA GmbH GitLab repository [`elga-gmbh/cda/beispielbefunde`](https://gitlab.com/elga-gmbh/cda/beispielbefunde) hosts synthetic Austrian CDA example documents (e-Impfpass, Ambulanzbefund, Laborbefund). Its root `LICENSE` file contains an MIT license text whose copyright line reads `Copyright (c) 2026 Nik` rather than `ELGA GmbH`, and GitLab project metadata lists no recognized license. Because the copyright attribution on that license file is unclear, no files were copied from `elga-gmbh/cda/beispielbefunde`. Instead, `samples/synthetic/elga-eimpfpass-synthetic.xml` was written from scratch with fictional data (`Max Mustermann`) following the public ELGA e-Impfpass CDA R2 structure.

## Synthetic samples (`samples/synthetic/`)

All files in `samples/synthetic/` are original MIT-licensed synthetic fixtures written for this repository:

| File | Purpose | Expected findings |
|---|---|---|
| `clean-cda.xml` | Minimal clean CDA R2 document | 0 errors, 0 warnings, 0 info; score `100/100` |
| `broken-cda.xml` | Demonstrates `CDA-N001`, `CDA-N002`, `CDA-N004`, `CDA-N005`, `CDA-N006`, `CDA-N007`, `CDA-N008` | 3 errors, 2 warnings, 3 info; score `45/100` |
| `elga-eimpfpass-synthetic.xml` | Synthetic Austrian ELGA-style immunization CDA R2 document (German narrative, ATC code `J07BA01`, `ID` on `<tr>`/`<td>`; also maps cleanly to FHIR R4 `Patient` + `Immunization` + `Provenance`) | 0 errors, 0 warnings, 0 info; score `100/100` |

## Test schema asset (`src/test/resources/`)

| File | Source | License |
|---|---|---|
| `sarif-schema-2.1.0.json` | [`oasis-tcs/sarif-spec`](https://github.com/oasis-tcs/sarif-spec/blob/main/sarif-2.1/schema/sarif-schema-2.1.0.json) (OASIS SARIF v2.1.0 Errata 01) | OASIS Open Standard (used strictly as a test-time JSON Schema validator fixture) |
