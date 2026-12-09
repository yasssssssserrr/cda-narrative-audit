# Test Corpus & Licensing

No real patient documents are stored in this repository. Every file in `samples/` is either a verified **CC0-1.0** public example containing fictional patient data or a synthetic XML document written for this project.

Expected findings for all files below are asserted in [`CorpusRegressionTest.java`](../src/test/java/de/ibourk/cda/CorpusRegressionTest.java).

## Public corpus files (`samples/corpus/`)

| Local file | Source | License (verified) | Expected findings |
|---|---|---|---|
| `hl7-ccda-r21-ccd.xml` | [`HL7/C-CDA-Examples`](https://github.com/HL7/C-CDA-Examples/blob/master/Documents/CCD/CCD%201/CCD.XML) (`Documents/CCD/CCD 1/CCD.XML`) | **CC0-1.0 Universal** (verified from root `LICENSE`) | 8 errors (`CDA-N001`: 8), 13 warnings (`CDA-N007`: 13), 68 info (`CDA-N005`: 28, `CDA-N006`: 40); score `0/100` |
| `hl7-ccda-r21-consultation-note.xml` | [`HL7/C-CDA-Examples`](https://github.com/HL7/C-CDA-Examples/blob/master/Documents/Consultation%20Note/Consultation_Note.xml) (`Documents/Consultation Note/Consultation_Note.xml`) | **CC0-1.0 Universal** (verified from root `LICENSE`) | 5 errors (`CDA-N001`: 5), 8 warnings (`CDA-N007`: 8), 55 info (`CDA-N005`: 22, `CDA-N006`: 33); score `0/100` |
| `onc-cures-summary-of-care.xml` | [`onc-healthit/2015-edition-cures-update-data`](https://github.com/onc-healthit/2015-edition-cures-update-data/blob/master/Security-tags-Summary-of-Care-receive-sample1.xml) (`Security-tags-Summary-of-Care-receive-sample1.xml`) | **CC0-1.0 Universal** (verified from root `LICENSE`) | 0 errors, 23 warnings (`CDA-N007`: 23), 57 info (`CDA-N005`: 24, `CDA-N006`: 33); score `0/100` (`PASS` at `--fail-on error`) |

### Notable real defects found in the HL7 C-CDA R2.1 examples

- In `hl7-ccda-r21-ccd.xml` (lines 693, 763, 803, 855, 873), Allergy entries point to `#allergytype1`, `#allergyseverity1`, `#allergytype2`, `#reactionseverity2`, and `#allergyseverity2`, while the narrative table only defines `ID="substance1"`, `ID="reaction1"`, `ID="substance2"`, and `ID="reaction2"`.
- In `hl7-ccda-r21-ccd.xml` (lines 1334, 1409, 1473), Immunization entries point to `#immun2`, `#immun3`, and `#immun4`, while line 1245 has a typo (`ID="immi4"`) and `#immun2`/`#immun3` are absent from the narrative table.
- In `hl7-ccda-r21-consultation-note.xml` (lines 379, 443, 480, 526, 542), the same five Allergy `#allergytype*` / `#allergyseverity*` / `#reactionseverity*` pointers are dangling.
- In `onc-cures-summary-of-care.xml`, ONC specifically modified the base sample to be error-free, and it produces `0` errors here (its 23 `CDA-N007` warnings come from structural codes such as `CONC`, `ASSERTION`, and `confidentialityCode` omitting `@displayName`).

## Austrian ELGA example documents (not copied)

The ELGA GmbH GitLab repository [`elga-gmbh/cda/beispielbefunde`](https://gitlab.com/elga-gmbh/cda/beispielbefunde) hosts synthetic Austrian CDA example documents (e-Impfpass, Ambulanzbefund, Laborbefund). Its root `LICENSE` file contains an MIT license text whose copyright line reads `Copyright (c) 2026 Nik` rather than `ELGA GmbH`, and GitLab project metadata lists no recognized license. Because the copyright attribution on that license file is unclear, no files were copied from `elga-gmbh/cda/beispielbefunde`. Instead, `samples/synthetic/elga-eimpfpass-synthetic.xml` was written from scratch with fictional data (`Max Mustermann`) following the public ELGA e-Impfpass CDA R2 structure.

## Synthetic samples (`samples/synthetic/`)

All files in `samples/synthetic/` are original MIT-licensed synthetic fixtures written for this repository:

| File | Purpose | Expected findings |
|---|---|---|
| `clean-cda.xml` | Minimal clean CDA R2 document | 0 errors, 0 warnings, 0 info; score `100/100` |
| `broken-cda.xml` | Demonstrates `CDA-N001`, `CDA-N002`, `CDA-N004`, `CDA-N005`, `CDA-N006`, `CDA-N007`, `CDA-N008` | 3 errors, 2 warnings, 3 info; score `45/100` |
| `elga-eimpfpass-synthetic.xml` | Synthetic Austrian ELGA-style immunization CDA R2 document (German narrative, ATC code, `ID` on `<tr>`/`<td>`) | 0 errors, 0 warnings, 0 info; score `100/100` |

## Test schema asset (`src/test/resources/`)

| File | Source | License |
|---|---|---|
| `sarif-schema-2.1.0.json` | [`oasis-tcs/sarif-spec`](https://github.com/oasis-tcs/sarif-spec/blob/main/sarif-2.1/schema/sarif-schema-2.1.0.json) (OASIS SARIF v2.1.0 Errata 01) | OASIS Open Standard (used strictly as a test-time JSON Schema validator fixture) |
