package de.ibourk.cda.map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import de.ibourk.cda.Cli;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure domain mapper from a C-CDA R2.1 CCD extract to a FHIR R4 {@code Bundle} ({@code type="transaction"})
 * containing {@code Patient}, {@code Condition}, {@code AllergyIntolerance}, {@code MedicationStatement},
 * and {@code Provenance}, paired with an explicit {@link LossReport}.
 *
 * <p>This mapping is intentionally lossy and never claims full CDA fidelity.
 */
public final class CdaToFhirMapper {

    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private static final Map<String, String> OID_TO_URI = Map.of(
            "2.16.840.1.113883.6.96", "http://snomed.info/sct",
            "2.16.840.1.113883.6.1", "http://loinc.org",
            "2.16.840.1.113883.6.88", "http://www.nlm.nih.gov/research/umls/rxnorm",
            "2.16.840.1.113883.12.292", "http://hl7.org/fhir/sid/cvx",
            "2.16.840.1.113883.6.90", "http://hl7.org/fhir/sid/icd-10-cm",
            "2.16.840.1.113883.6.103", "http://hl7.org/fhir/sid/icd-9-cm",
            "2.16.840.1.113883.6.73", "http://www.whocc.no/atc",
            "2.16.840.1.113883.4.9", "http://fdasis.nlm.nih.gov",
            "2.16.840.1.113883.6.209", "http://hl7.org/fhir/ndfrt");

    private static final Pattern CDA_TS = Pattern.compile(
            "^(\\d{4})(?:(\\d{2})(?:(\\d{2})(?:(\\d{2})(\\d{2})(?:(\\d{2}))?([+-]\\d{4}|Z)?)?)?)?$");
    private static final Pattern OID_PATTERN = Pattern.compile("^[0-9]+(\\.[0-9]+)+$");
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    public record MappingResult(Map<String, Object> bundle, LossReport lossReport) {
        public String bundleJson() {
            try {
                return MAPPER.writeValueAsString(bundle) + "\n";
            } catch (JsonProcessingException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    private CdaToFhirMapper() {
    }

    public static MappingResult map(String sourceFile, CcdExtract ccd) {
        String docKey = ccd.documentIdFormatted();
        var entries = new ArrayList<Map<String, Object>>();
        var mapped = new ArrayList<LossReport.MappedItem>();
        var unmapped = new ArrayList<LossReport.UnmappedItem>();
        var resourceCounts = new LinkedHashMap<String, Integer>();
        var usedUrns = new HashSet<String>();
        var provenanceTargets = new ArrayList<Map<String, Object>>();

        for (CcdExtract.HeaderItem h : ccd.unmappedHeaderElements()) {
            unmapped.add(new LossReport.UnmappedItem(h.xpath(), "Header/" + h.name(), h.reason()));
        }

        // 1. Patient
        String patientFullUrl = null;
        if (ccd.patient() != null) {
            String patKey = !ccd.patient().identifiers().isEmpty()
                    ? identifierKey(ccd.patient().identifiers().get(0))
                    : ccd.patient().xpath();
            patientFullUrl = uniqueUrn(usedUrns, docKey, "Patient", patKey);
            Map<String, Object> patient = buildPatient(ccd.patient());
            addEntry(entries, patientFullUrl, "Patient", patient, resourceCounts);
            provenanceTargets.add(Map.of("reference", patientFullUrl));
            mapped.add(new LossReport.MappedItem(ccd.patient().xpath(), "recordTarget/patientRole", "Patient", patientFullUrl));
            for (String field : ccd.patient().unmappedFields()) {
                unmapped.add(new LossReport.UnmappedItem(
                        ccd.patient().xpath() + "/" + field,
                        field,
                        "Patient demographic detail not mapped in Phase 2 minimal Patient profile"));
            }
        } else {
            unmapped.add(new LossReport.UnmappedItem(
                    "/ClinicalDocument/recordTarget",
                    "recordTarget",
                    "Missing recordTarget/patientRole; no Patient resource generated"));
        }

        // 2. Sections
        for (CcdExtract.SectionData section : ccd.sections()) {
            switch (section.loincCode()) {
                case CdaClinicalExtractor.LOINC_PROBLEMS, CdaClinicalExtractor.LOINC_HEALTH_CONCERNS -> mapProblems(
                        docKey, ccd, section, patientFullUrl, usedUrns, entries, provenanceTargets,
                        resourceCounts, mapped, unmapped);
                case CdaClinicalExtractor.LOINC_ALLERGIES -> mapAllergies(
                        docKey, ccd, section, patientFullUrl, usedUrns, entries, provenanceTargets,
                        resourceCounts, mapped, unmapped);
                case CdaClinicalExtractor.LOINC_MEDICATIONS -> mapMedications(
                        docKey, ccd, section, patientFullUrl, usedUrns, entries, provenanceTargets,
                        resourceCounts, mapped, unmapped);
                case CdaClinicalExtractor.LOINC_IMMUNIZATIONS -> mapImmunizations(
                        docKey, ccd, section, patientFullUrl, usedUrns, entries, provenanceTargets,
                        resourceCounts, mapped, unmapped);
                case CdaClinicalExtractor.LOINC_VITAL_SIGNS -> mapObservations(
                        docKey, ccd, section, patientFullUrl, "vital-signs", "Vital Signs", usedUrns,
                        entries, provenanceTargets, resourceCounts, mapped, unmapped);
                case CdaClinicalExtractor.LOINC_RESULTS -> mapObservations(
                        docKey, ccd, section, patientFullUrl, "laboratory", "Laboratory", usedUrns,
                        entries, provenanceTargets, resourceCounts, mapped, unmapped);
                case CdaClinicalExtractor.LOINC_HEALTH_STATUS_OUTCOMES -> mapObservations(
                        docKey, ccd, section, patientFullUrl, "exam", "Exam", usedUrns,
                        entries, provenanceTargets, resourceCounts, mapped, unmapped);
                case CdaClinicalExtractor.LOINC_PROCEDURES -> mapProcedures(
                        docKey, ccd, section, patientFullUrl, usedUrns, entries, provenanceTargets,
                        resourceCounts, mapped, unmapped);
                case CdaClinicalExtractor.LOINC_ENCOUNTERS -> mapEncounters(
                        docKey, ccd, section, patientFullUrl, usedUrns, entries, provenanceTargets,
                        resourceCounts, mapped, unmapped);
                case CdaClinicalExtractor.LOINC_SOCIAL_HISTORY -> mapObservations(
                        docKey, ccd, section, patientFullUrl, "social-history", "Social History", usedUrns,
                        entries, provenanceTargets, resourceCounts, mapped, unmapped);
                case CdaClinicalExtractor.LOINC_FAMILY_HISTORY -> mapFamilyHistories(
                        docKey, ccd, section, patientFullUrl, usedUrns, entries, provenanceTargets,
                        resourceCounts, mapped, unmapped);
                case CdaClinicalExtractor.LOINC_CARE_PLAN, CdaClinicalExtractor.LOINC_INTERVENTIONS -> mapCarePlan(
                        docKey, ccd, section, patientFullUrl, usedUrns, entries, provenanceTargets,
                        resourceCounts, mapped, unmapped);
                case CdaClinicalExtractor.LOINC_GOALS -> mapGoals(
                        docKey, ccd, section, patientFullUrl, usedUrns, entries, provenanceTargets,
                        resourceCounts, mapped, unmapped);
                default -> {
                    String label = section.title().isBlank()
                            ? "Section (LOINC " + section.loincCode() + ")"
                            : "Section '" + section.title() + "' (LOINC " + section.loincCode() + ")";
                    unmapped.add(new LossReport.UnmappedItem(
                            section.xpath(),
                            label,
                            "Section not in mapped clinical summary scope (15 core sections supported); "
                                    + section.entryCount() + " entry element(s) skipped"));
                }
            }
        }

        // 3. Provenance pointing back to source ClinicalDocument.id
        if (!provenanceTargets.isEmpty()) {
            String provUrl = uniqueUrn(usedUrns, docKey, "Provenance", "document-provenance");
            Map<String, Object> provenance = buildProvenance(ccd, provenanceTargets, unmapped);
            addEntry(entries, provUrl, "Provenance", provenance, resourceCounts);
            mapped.add(new LossReport.MappedItem("/ClinicalDocument/id", "ClinicalDocument.id", "Provenance", provUrl));
        }

        var bundle = new LinkedHashMap<String, Object>();
        bundle.put("resourceType", "Bundle");
        bundle.put("id", DeterministicUuid.uuid(docKey, "Bundle", "transaction"));
        bundle.put("type", "transaction");
        bundle.put("entry", entries);

        var lossReport = new LossReport(
                sourceFile,
                docKey,
                "CDA R2 Clinical Summary (LOINC " + (ccd.documentCode() != null ? ccd.documentCode() : "unspecified") + ")",
                Collections.unmodifiableMap(resourceCounts),
                List.copyOf(mapped),
                List.copyOf(unmapped));
        return new MappingResult(bundle, lossReport);
    }

    private static Map<String, Object> buildPatient(CcdExtract.PatientData p) {
        var res = new LinkedHashMap<String, Object>();
        res.put("resourceType", "Patient");

        var ids = new ArrayList<Map<String, Object>>();
        for (CcdExtract.IdentifierData id : p.identifiers()) {
            Map<String, Object> fhirId = toFhirIdentifier(id.root(), id.extension());
            if (fhirId != null) {
                ids.add(fhirId);
            }
        }
        if (!ids.isEmpty()) {
            res.put("identifier", ids);
        }

        var names = new ArrayList<Map<String, Object>>();
        for (CcdExtract.NameData n : p.names()) {
            var name = new LinkedHashMap<String, Object>();
            if (n.family() != null && !n.family().isBlank()) {
                name.put("family", n.family());
            }
            if (!n.given().isEmpty()) {
                name.put("given", n.given());
            }
            if (!n.prefix().isEmpty()) {
                name.put("prefix", n.prefix());
            }
            if (!n.suffix().isEmpty()) {
                name.put("suffix", n.suffix());
            }
            if (!name.isEmpty()) {
                names.add(name);
            }
        }
        if (!names.isEmpty()) {
            res.put("name", names);
        }

        var telecoms = new ArrayList<Map<String, Object>>();
        for (CcdExtract.TelecomData t : p.telecoms()) {
            Map<String, Object> cp = toContactPoint(t);
            if (cp != null) {
                telecoms.add(cp);
            }
        }
        if (!telecoms.isEmpty()) {
            res.put("telecom", telecoms);
        }

        if (p.genderCode() != null) {
            res.put("gender", mapGender(p.genderCode()));
        }
        String birthDate = toFhirDate(p.birthTime());
        if (birthDate != null) {
            res.put("birthDate", birthDate);
        }

        var addresses = new ArrayList<Map<String, Object>>();
        for (CcdExtract.AddressData a : p.addresses()) {
            var addr = new LinkedHashMap<String, Object>();
            if (!a.lines().isEmpty()) {
                addr.put("line", a.lines());
            }
            putIfNonBlank(addr, "city", a.city());
            putIfNonBlank(addr, "state", a.state());
            putIfNonBlank(addr, "postalCode", a.postalCode());
            putIfNonBlank(addr, "country", a.country());
            if (!addr.isEmpty()) {
                addresses.add(addr);
            }
        }
        if (!addresses.isEmpty()) {
            res.put("address", addresses);
        }
        return res;
    }

    private static void mapProblems(
            String docKey,
            CcdExtract ccd,
            CcdExtract.SectionData section,
            String patientFullUrl,
            Set<String> usedUrns,
            List<Map<String, Object>> entries,
            List<Map<String, Object>> provenanceTargets,
            Map<String, Integer> resourceCounts,
            List<LossReport.MappedItem> mapped,
            List<LossReport.UnmappedItem> unmapped) {
        if (patientFullUrl == null) {
            unmapped.add(new LossReport.UnmappedItem(
                    section.xpath(), "Problems section", "Skipped because Condition.subject requires a Patient"));
            return;
        }
        for (CcdExtract.ProblemData prob : section.problems()) {
            String narrativeText = resolveNarrative(ccd, prob.narrativeRef());
            if (prob.valueCode() == null || !prob.valueCode().isUsable()) {
                unmapped.add(new LossReport.UnmappedItem(
                        prob.xpath(), "Problem observation", "No usable non-nullFlavor coded value; Condition skipped"));
                continue;
            }
            String key = prob.elementId() != null ? prob.elementId() : prob.xpath();
            String fullUrl = uniqueUrn(usedUrns, docKey, "Condition", key);

            String onset = toFhirDateTime(prob.onsetTime());
            String abatement = toFhirDateTime(prob.abatementTime());
            String clinicalStatus = mapConditionClinicalStatus(prob.concernStatus(), abatement != null);
            String verStatus = prob.negated() ? "refuted" : "confirmed";

            var cond = new LinkedHashMap<String, Object>();
            cond.put("resourceType", "Condition");
            putSourceIdentifier(cond, prob.elementId());
            cond.put("clinicalStatus", codingConcept(
                    "http://terminology.hl7.org/CodeSystem/condition-clinical", clinicalStatus, null));
            cond.put("verificationStatus", codingConcept(
                    "http://terminology.hl7.org/CodeSystem/condition-ver-status", verStatus, null));
            cond.put("category", List.of(codingConcept(
                    "http://terminology.hl7.org/CodeSystem/condition-category",
                    "problem-list-item", "Problem List Item")));
            cond.put("code", toCodeableConcept(prob.valueCode(), narrativeText));
            cond.put("subject", Map.of("reference", patientFullUrl));
            if (onset != null) {
                cond.put("onsetDateTime", onset);
            }
            if (abatement != null) {
                cond.put("abatementDateTime", abatement);
            }

            addEntry(entries, fullUrl, "Condition", cond, resourceCounts);
            provenanceTargets.add(Map.of("reference", fullUrl));
            mapped.add(new LossReport.MappedItem(prob.xpath(), "Problem observation", "Condition", fullUrl));

            for (String sub : prob.unmappedSubElements()) {
                unmapped.add(new LossReport.UnmappedItem(
                        prob.xpath() + "/" + sub, sub, "Sub-element not mapped onto Condition"));
            }
        }
    }

    private static void mapAllergies(
            String docKey,
            CcdExtract ccd,
            CcdExtract.SectionData section,
            String patientFullUrl,
            Set<String> usedUrns,
            List<Map<String, Object>> entries,
            List<Map<String, Object>> provenanceTargets,
            Map<String, Integer> resourceCounts,
            List<LossReport.MappedItem> mapped,
            List<LossReport.UnmappedItem> unmapped) {
        if (patientFullUrl == null) {
            unmapped.add(new LossReport.UnmappedItem(
                    section.xpath(), "Allergies section", "Skipped because AllergyIntolerance.patient requires a Patient"));
            return;
        }
        for (CcdExtract.AllergyData allergy : section.allergies()) {
            CcdExtract.CodingData substance = (allergy.substanceCode() != null && allergy.substanceCode().isUsable())
                    ? allergy.substanceCode()
                    : allergy.assertionType();
            String narrativeText = resolveNarrative(ccd, allergy.narrativeRef());
            if ((substance == null || !substance.isUsable()) && narrativeText == null) {
                unmapped.add(new LossReport.UnmappedItem(
                        allergy.xpath(), "Allergy observation", "No usable substance code or narrative; AllergyIntolerance skipped"));
                continue;
            }
            String key = allergy.elementId() != null ? allergy.elementId() : allergy.xpath();
            String fullUrl = uniqueUrn(usedUrns, docKey, "AllergyIntolerance", key);

            String clinicalStatus = mapAllergyClinicalStatus(allergy.concernStatus());
            String verStatus = allergy.negated() ? "refuted" : "confirmed";

            var res = new LinkedHashMap<String, Object>();
            res.put("resourceType", "AllergyIntolerance");
            putSourceIdentifier(res, allergy.elementId());
            res.put("clinicalStatus", codingConcept(
                    "http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical", clinicalStatus, null));
            res.put("verificationStatus", codingConcept(
                    "http://terminology.hl7.org/CodeSystem/allergyintolerance-verification", verStatus, null));

            String type = mapAllergyType(allergy.assertionType());
            if (type != null) {
                res.put("type", type);
            }
            String category = mapAllergyCategory(allergy.assertionType());
            if (category != null) {
                res.put("category", List.of(category));
            }
            res.put("code", substance != null && substance.isUsable()
                    ? toCodeableConcept(substance, narrativeText)
                    : Map.of("text", narrativeText));
            res.put("patient", Map.of("reference", patientFullUrl));

            String onset = toFhirDateTime(allergy.onsetTime());
            if (onset != null) {
                res.put("onsetDateTime", onset);
            }

            if (!allergy.reactions().isEmpty()) {
                var reactions = new ArrayList<Map<String, Object>>();
                for (CcdExtract.ReactionData rx : allergy.reactions()) {
                    var rxObj = new LinkedHashMap<String, Object>();
                    rxObj.put("manifestation", List.of(toCodeableConcept(rx.manifestation(), null)));
                    String sev = mapReactionSeverity(rx.severityCode());
                    if (sev != null) {
                        rxObj.put("severity", sev);
                    }
                    reactions.add(rxObj);
                }
                res.put("reaction", reactions);
            }

            addEntry(entries, fullUrl, "AllergyIntolerance", res, resourceCounts);
            provenanceTargets.add(Map.of("reference", fullUrl));
            mapped.add(new LossReport.MappedItem(allergy.xpath(), "Allergy observation", "AllergyIntolerance", fullUrl));

            for (String sub : allergy.unmappedSubElements()) {
                unmapped.add(new LossReport.UnmappedItem(
                        allergy.xpath() + "/" + sub, sub, "Sub-element not mapped onto AllergyIntolerance"));
            }
        }
    }

    private static void mapMedications(
            String docKey,
            CcdExtract ccd,
            CcdExtract.SectionData section,
            String patientFullUrl,
            Set<String> usedUrns,
            List<Map<String, Object>> entries,
            List<Map<String, Object>> provenanceTargets,
            Map<String, Integer> resourceCounts,
            List<LossReport.MappedItem> mapped,
            List<LossReport.UnmappedItem> unmapped) {
        if (patientFullUrl == null) {
            unmapped.add(new LossReport.UnmappedItem(
                    section.xpath(), "Medications section", "Skipped because MedicationStatement.subject requires a Patient"));
            return;
        }
        for (CcdExtract.MedicationData med : section.medications()) {
            String narrativeText = resolveNarrative(ccd, med.narrativeRef());
            String fallbackText = (narrativeText != null && !narrativeText.isBlank())
                    ? narrativeText
                    : (med.productName() != null && !med.productName().isBlank() ? med.productName() : null);
            boolean hasCode = med.productCode() != null && med.productCode().isUsable();
            if (!hasCode && fallbackText == null) {
                unmapped.add(new LossReport.UnmappedItem(
                        med.xpath(), "Medication activity", "No usable product code or narrative text; MedicationStatement skipped"));
                continue;
            }

            String key = med.elementId() != null ? med.elementId() : med.xpath();
            String fullUrl = uniqueUrn(usedUrns, docKey, "MedicationStatement", key);

            var res = new LinkedHashMap<String, Object>();
            res.put("resourceType", "MedicationStatement");
            putSourceIdentifier(res, med.elementId());
            res.put("status", med.negated() ? "not-taken" : mapMedStatus(med.statusCode()));
            res.put("medicationCodeableConcept", hasCode
                    ? toCodeableConcept(med.productCode(), fallbackText)
                    : Map.of("text", fallbackText));
            res.put("subject", Map.of("reference", patientFullUrl));

            String start = toFhirDateTime(med.effectiveStart());
            String end = toFhirDateTime(med.effectiveEnd());
            String point = toFhirDateTime(med.effectivePoint());
            if (start != null || end != null) {
                var period = new LinkedHashMap<String, Object>();
                if (start != null) {
                    period.put("start", start);
                }
                if (end != null) {
                    period.put("end", end);
                }
                res.put("effectivePeriod", period);
            } else if (point != null) {
                res.put("effectiveDateTime", point);
            }

            Map<String, Object> dosage = buildDosage(med, narrativeText, unmapped);
            if (dosage != null) {
                res.put("dosage", List.of(dosage));
            }

            addEntry(entries, fullUrl, "MedicationStatement", res, resourceCounts);
            provenanceTargets.add(Map.of("reference", fullUrl));
            mapped.add(new LossReport.MappedItem(med.xpath(), "Medication substanceAdministration", "MedicationStatement", fullUrl));

            for (String sub : med.unmappedSubElements()) {
                unmapped.add(new LossReport.UnmappedItem(
                        med.xpath() + "/" + sub, sub, "Sub-element not mapped onto MedicationStatement"));
            }
        }
    }

    private static void mapImmunizations(
            String docKey,
            CcdExtract ccd,
            CcdExtract.SectionData section,
            String patientFullUrl,
            Set<String> usedUrns,
            List<Map<String, Object>> entries,
            List<Map<String, Object>> provenanceTargets,
            Map<String, Integer> resourceCounts,
            List<LossReport.MappedItem> mapped,
            List<LossReport.UnmappedItem> unmapped) {
        if (patientFullUrl == null) {
            unmapped.add(new LossReport.UnmappedItem(
                    section.xpath(), "Immunizations section", "Skipped because Immunization.patient requires a Patient"));
            return;
        }
        for (CcdExtract.ImmunizationData imm : section.immunizations()) {
            String narrativeText = resolveNarrative(ccd, imm.narrativeRef());
            String fallbackText = (narrativeText != null && !narrativeText.isBlank())
                    ? narrativeText
                    : (imm.vaccineName() != null && !imm.vaccineName().isBlank() ? imm.vaccineName() : null);
            boolean hasCode = imm.vaccineCode() != null && imm.vaccineCode().isUsable();
            if (!hasCode && fallbackText == null) {
                unmapped.add(new LossReport.UnmappedItem(
                        imm.xpath(), "Immunization entry", "No usable vaccine code or narrative text; Immunization skipped"));
                continue;
            }
            String key = imm.elementId() != null ? imm.elementId() : imm.xpath();
            String fullUrl = uniqueUrn(usedUrns, docKey, "Immunization", key);

            var res = new LinkedHashMap<String, Object>();
            res.put("resourceType", "Immunization");
            putSourceIdentifier(res, imm.elementId());
            res.put("status", imm.negated() ? "not-done" : "completed");
            res.put("vaccineCode", hasCode
                    ? toCodeableConcept(imm.vaccineCode(), fallbackText)
                    : Map.of("text", fallbackText));
            res.put("patient", Map.of("reference", patientFullUrl));

            String occurrence = toFhirDateTime(imm.occurrenceTime());
            if (occurrence != null) {
                res.put("occurrenceDateTime", occurrence);
            } else {
                res.put("occurrenceString", "unknown");
                unmapped.add(new LossReport.UnmappedItem(
                        imm.xpath() + "/effectiveTime", "effectiveTime",
                        "Missing or unparseable immunization date; occurrenceString set to 'unknown'"));
            }
            if (imm.lotNumber() != null && !imm.lotNumber().isBlank()) {
                res.put("lotNumber", imm.lotNumber());
            }
            if (imm.routeCode() != null && imm.routeCode().isUsable()) {
                res.put("route", toCodeableConcept(imm.routeCode(), null));
            }
            if (imm.doseValue() != null) {
                try {
                    BigDecimal numeric = new BigDecimal(imm.doseValue());
                    var qty = new LinkedHashMap<String, Object>();
                    qty.put("value", numeric);
                    if (imm.doseUnit() != null && !imm.doseUnit().isBlank()) {
                        qty.put("unit", imm.doseUnit());
                    }
                    res.put("doseQuantity", qty);
                } catch (NumberFormatException e) {
                    unmapped.add(new LossReport.UnmappedItem(
                            imm.xpath() + "/doseQuantity", "doseQuantity",
                            "Non-numeric doseQuantity value '" + imm.doseValue() + "' skipped"));
                }
            }

            addEntry(entries, fullUrl, "Immunization", res, resourceCounts);
            provenanceTargets.add(Map.of("reference", fullUrl));
            mapped.add(new LossReport.MappedItem(imm.xpath(), "Immunization substanceAdministration", "Immunization", fullUrl));

            for (String sub : imm.unmappedSubElements()) {
                unmapped.add(new LossReport.UnmappedItem(
                        imm.xpath() + "/" + sub, sub, "Sub-element not mapped onto Immunization"));
            }
        }
    }

    private static void mapObservations(
            String docKey,
            CcdExtract ccd,
            CcdExtract.SectionData section,
            String patientFullUrl,
            String categoryCode,
            String categoryDisplay,
            Set<String> usedUrns,
            List<Map<String, Object>> entries,
            List<Map<String, Object>> provenanceTargets,
            Map<String, Integer> resourceCounts,
            List<LossReport.MappedItem> mapped,
            List<LossReport.UnmappedItem> unmapped) {
        if (patientFullUrl == null) {
            unmapped.add(new LossReport.UnmappedItem(
                    section.xpath(), categoryDisplay + " section", "Skipped because Observation.subject requires a Patient"));
            return;
        }
        for (CcdExtract.ObservationData obs : section.observations()) {
            String narrativeText = resolveNarrative(ccd, obs.narrativeRef());
            boolean hasCode = obs.code() != null && obs.code().isUsable();
            if (!hasCode && narrativeText == null) {
                unmapped.add(new LossReport.UnmappedItem(
                        obs.xpath(), categoryDisplay + " observation", "No usable code or narrative text; Observation skipped"));
                continue;
            }
            String key = obs.elementId() != null ? obs.elementId() : obs.xpath();
            String fullUrl = uniqueUrn(usedUrns, docKey, "Observation", key);

            var res = new LinkedHashMap<String, Object>();
            res.put("resourceType", "Observation");
            putSourceIdentifier(res, obs.elementId());
            res.put("status", mapObsStatus(obs.statusCode()));
            res.put("category", List.of(codingConcept(
                    "http://terminology.hl7.org/CodeSystem/observation-category", categoryCode, categoryDisplay)));
            res.put("code", hasCode
                    ? toCodeableConcept(obs.code(), narrativeText)
                    : Map.of("text", narrativeText));
            res.put("subject", Map.of("reference", patientFullUrl));

            String eff = toFhirDateTime(obs.effectiveTime());
            if (eff != null) {
                res.put("effectiveDateTime", eff);
            }

            if ("PQ".equals(obs.valueType()) && obs.quantityValue() != null) {
                try {
                    BigDecimal numeric = new BigDecimal(obs.quantityValue());
                    var qty = new LinkedHashMap<String, Object>();
                    qty.put("value", numeric);
                    if (obs.quantityUnit() != null && !obs.quantityUnit().isBlank()) {
                        qty.put("unit", obs.quantityUnit());
                    }
                    res.put("valueQuantity", qty);
                } catch (NumberFormatException e) {
                    res.put("valueString", obs.quantityValue());
                }
            } else if ("CD".equals(obs.valueType()) && obs.valueCode() != null && obs.valueCode().isUsable()) {
                res.put("valueCodeableConcept", toCodeableConcept(obs.valueCode(), null));
            } else if (obs.valueString() != null && !obs.valueString().isBlank()) {
                res.put("valueString", obs.valueString());
            }

            if (obs.interpretationCode() != null && obs.interpretationCode().isUsable()) {
                res.put("interpretation", List.of(toCodeableConcept(obs.interpretationCode(), null)));
            }
            if (obs.referenceRangeText() != null && !obs.referenceRangeText().isBlank()) {
                res.put("referenceRange", List.of(Map.of("text", obs.referenceRangeText())));
            }

            addEntry(entries, fullUrl, "Observation", res, resourceCounts);
            provenanceTargets.add(Map.of("reference", fullUrl));
            mapped.add(new LossReport.MappedItem(
                    obs.xpath(), categoryDisplay + " observation", "Observation", fullUrl));

            for (String sub : obs.unmappedSubElements()) {
                unmapped.add(new LossReport.UnmappedItem(
                        obs.xpath() + "/" + sub, sub, "Sub-element not mapped onto Observation"));
            }
        }
    }

    private static void mapProcedures(
            String docKey,
            CcdExtract ccd,
            CcdExtract.SectionData section,
            String patientFullUrl,
            Set<String> usedUrns,
            List<Map<String, Object>> entries,
            List<Map<String, Object>> provenanceTargets,
            Map<String, Integer> resourceCounts,
            List<LossReport.MappedItem> mapped,
            List<LossReport.UnmappedItem> unmapped) {
        if (patientFullUrl == null) {
            unmapped.add(new LossReport.UnmappedItem(
                    section.xpath(), "Procedures section", "Skipped because Procedure.subject requires a Patient"));
            return;
        }
        for (CcdExtract.ProcedureData proc : section.procedures()) {
            String narrativeText = resolveNarrative(ccd, proc.narrativeRef());
            boolean hasCode = proc.code() != null && proc.code().isUsable();
            if (!hasCode && narrativeText == null) {
                unmapped.add(new LossReport.UnmappedItem(
                        proc.xpath(), "Procedure entry", "No usable code or narrative text; Procedure skipped"));
                continue;
            }
            String key = proc.elementId() != null ? proc.elementId() : proc.xpath();
            String fullUrl = uniqueUrn(usedUrns, docKey, "Procedure", key);

            var res = new LinkedHashMap<String, Object>();
            res.put("resourceType", "Procedure");
            putSourceIdentifier(res, proc.elementId());
            res.put("status", proc.negated() ? "not-done" : mapProcStatus(proc.statusCode()));
            res.put("code", hasCode
                    ? toCodeableConcept(proc.code(), narrativeText)
                    : Map.of("text", narrativeText));
            res.put("subject", Map.of("reference", patientFullUrl));

            String start = toFhirDateTime(proc.performedStart());
            String end = toFhirDateTime(proc.performedEnd());
            String point = toFhirDateTime(proc.performedPoint());
            if (start != null || end != null) {
                var period = new LinkedHashMap<String, Object>();
                if (start != null) {
                    period.put("start", start);
                }
                if (end != null) {
                    period.put("end", end);
                }
                res.put("performedPeriod", period);
            } else if (point != null) {
                res.put("performedDateTime", point);
            }
            if (proc.bodySiteCode() != null && proc.bodySiteCode().isUsable()) {
                res.put("bodySite", List.of(toCodeableConcept(proc.bodySiteCode(), null)));
            }

            addEntry(entries, fullUrl, "Procedure", res, resourceCounts);
            provenanceTargets.add(Map.of("reference", fullUrl));
            mapped.add(new LossReport.MappedItem(proc.xpath(), "Procedure entry", "Procedure", fullUrl));

            for (String sub : proc.unmappedSubElements()) {
                unmapped.add(new LossReport.UnmappedItem(
                        proc.xpath() + "/" + sub, sub, "Sub-element not mapped onto Procedure"));
            }
        }
    }

    private static String mapObsStatus(String cdaStatus) {
        if (cdaStatus == null) {
            return "final";
        }
        return switch (cdaStatus.toLowerCase(Locale.ROOT)) {
            case "completed" -> "final";
            case "active" -> "preliminary";
            case "aborted", "cancelled" -> "cancelled";
            default -> "unknown";
        };
    }

    private static String mapProcStatus(String cdaStatus) {
        if (cdaStatus == null) {
            return "completed";
        }
        return switch (cdaStatus.toLowerCase(Locale.ROOT)) {
            case "completed" -> "completed";
            case "active" -> "in-progress";
            case "aborted", "cancelled" -> "stopped";
            case "new" -> "preparation";
            default -> "unknown";
        };
    }

    private static void mapEncounters(
            String docKey,
            CcdExtract ccd,
            CcdExtract.SectionData section,
            String patientFullUrl,
            Set<String> usedUrns,
            List<Map<String, Object>> entries,
            List<Map<String, Object>> provenanceTargets,
            Map<String, Integer> resourceCounts,
            List<LossReport.MappedItem> mapped,
            List<LossReport.UnmappedItem> unmapped) {
        if (patientFullUrl == null) {
            unmapped.add(new LossReport.UnmappedItem(
                    section.xpath(), "Encounters section", "Skipped because Encounter.subject requires a Patient"));
            return;
        }
        for (CcdExtract.EncounterData enc : section.encounters()) {
            String narrativeText = resolveNarrative(ccd, enc.narrativeRef());
            boolean hasCode = enc.code() != null && enc.code().isUsable();
            String key = enc.elementId() != null ? enc.elementId() : enc.xpath();
            String fullUrl = uniqueUrn(usedUrns, docKey, "Encounter", key);

            var res = new LinkedHashMap<String, Object>();
            res.put("resourceType", "Encounter");
            putSourceIdentifier(res, enc.elementId());
            res.put("status", mapEncounterStatus(enc.statusCode()));
            res.put("class", Map.of(
                    "system", "http://terminology.hl7.org/CodeSystem/v3-ActCode",
                    "code", "AMB",
                    "display", "ambulatory"));
            if (hasCode || narrativeText != null) {
                res.put("type", List.of(hasCode
                        ? toCodeableConcept(enc.code(), narrativeText)
                        : Map.of("text", narrativeText)));
            }
            res.put("subject", Map.of("reference", patientFullUrl));

            String start = toFhirDateTime(enc.startTime() != null ? enc.startTime() : enc.pointTime());
            String end = toFhirDateTime(enc.endTime());
            if (start != null || end != null) {
                var period = new LinkedHashMap<String, Object>();
                if (start != null) {
                    period.put("start", start);
                }
                if (end != null) {
                    period.put("end", end);
                }
                res.put("period", period);
            }

            addEntry(entries, fullUrl, "Encounter", res, resourceCounts);
            provenanceTargets.add(Map.of("reference", fullUrl));
            mapped.add(new LossReport.MappedItem(enc.xpath(), "Encounter entry", "Encounter", fullUrl));
            unmapped.add(new LossReport.UnmappedItem(
                    enc.xpath() + "/class", "Encounter.class",
                    "CDA <encounter> has no class attribute; Encounter.class defaulted to AMB (ambulatory)"));

            for (String sub : enc.unmappedSubElements()) {
                unmapped.add(new LossReport.UnmappedItem(
                        enc.xpath() + "/" + sub, sub, "Sub-element not mapped onto Encounter"));
            }
        }
    }

    private static void mapFamilyHistories(
            String docKey,
            CcdExtract ccd,
            CcdExtract.SectionData section,
            String patientFullUrl,
            Set<String> usedUrns,
            List<Map<String, Object>> entries,
            List<Map<String, Object>> provenanceTargets,
            Map<String, Integer> resourceCounts,
            List<LossReport.MappedItem> mapped,
            List<LossReport.UnmappedItem> unmapped) {
        if (patientFullUrl == null) {
            unmapped.add(new LossReport.UnmappedItem(
                    section.xpath(), "Family History section",
                    "Skipped because FamilyMemberHistory.patient requires a Patient"));
            return;
        }
        for (CcdExtract.FamilyHistoryData fh : section.familyHistories()) {
            String key = fh.elementId() != null ? fh.elementId() : fh.xpath();
            String fullUrl = uniqueUrn(usedUrns, docKey, "FamilyMemberHistory", key);

            var res = new LinkedHashMap<String, Object>();
            res.put("resourceType", "FamilyMemberHistory");
            putSourceIdentifier(res, fh.elementId());
            res.put("status", "completed");
            res.put("patient", Map.of("reference", patientFullUrl));
            if (fh.relationshipCode() != null && fh.relationshipCode().isUsable()) {
                res.put("relationship", toCodeableConcept(fh.relationshipCode(), null));
            } else {
                res.put("relationship", codingConcept(
                        "http://terminology.hl7.org/CodeSystem/v3-RoleCode", "FAMMEMB", "family member"));
            }

            if (!fh.conditions().isEmpty()) {
                var conds = new ArrayList<Map<String, Object>>();
                for (CcdExtract.FamilyConditionData fc : fh.conditions()) {
                    if (fc.negated()) {
                        unmapped.add(new LossReport.UnmappedItem(
                                fc.xpath(), "Family History observation (negated)",
                                "Negated family history observation (negationInd='true') omitted to avoid false-positive FamilyMemberHistory.condition"));
                        continue;
                    }
                    String txt = resolveNarrative(ccd, fc.narrativeRef());
                    boolean hasCode = fc.code() != null && fc.code().isUsable();
                    if (hasCode || (txt != null && !txt.isBlank())) {
                        conds.add(Map.of("code", hasCode
                                ? toCodeableConcept(fc.code(), txt)
                                : Map.of("text", txt)));
                    }
                    for (String sub : fc.unmappedSubElements()) {
                        unmapped.add(new LossReport.UnmappedItem(
                                fc.xpath() + "/" + sub, sub, "Sub-element not mapped onto FamilyMemberHistory.condition"));
                    }
                }
                if (!conds.isEmpty()) {
                    res.put("condition", conds);
                }
            }

            addEntry(entries, fullUrl, "FamilyMemberHistory", res, resourceCounts);
            provenanceTargets.add(Map.of("reference", fullUrl));
            mapped.add(new LossReport.MappedItem(fh.xpath(), "Family History organizer", "FamilyMemberHistory", fullUrl));

            for (String sub : fh.unmappedSubElements()) {
                unmapped.add(new LossReport.UnmappedItem(
                        fh.xpath() + "/" + sub, sub, "Sub-element not mapped onto FamilyMemberHistory"));
            }
        }
    }

    private static void mapCarePlan(
            String docKey,
            CcdExtract ccd,
            CcdExtract.SectionData section,
            String patientFullUrl,
            Set<String> usedUrns,
            List<Map<String, Object>> entries,
            List<Map<String, Object>> provenanceTargets,
            Map<String, Integer> resourceCounts,
            List<LossReport.MappedItem> mapped,
            List<LossReport.UnmappedItem> unmapped) {
        String sectionLabel = CdaClinicalExtractor.LOINC_INTERVENTIONS.equals(section.loincCode())
                ? "Interventions section"
                : "Plan of Treatment section";
        if (patientFullUrl == null) {
            unmapped.add(new LossReport.UnmappedItem(
                    section.xpath(), sectionLabel, "Skipped because CarePlan.subject requires a Patient"));
            return;
        }
        if (section.carePlanActivities().isEmpty()) {
            unmapped.add(new LossReport.UnmappedItem(
                    section.xpath(), sectionLabel, "Section has no structured activities; CarePlan skipped"));
            return;
        }
        var activities = new ArrayList<Map<String, Object>>();
        for (CcdExtract.CarePlanActivityData act : section.carePlanActivities()) {
            String txt = resolveNarrative(ccd, act.narrativeRef());
            boolean hasCode = act.code() != null && act.code().isUsable();
            if (!hasCode && (txt == null || txt.isBlank())) {
                unmapped.add(new LossReport.UnmappedItem(
                        act.xpath(), "CarePlan activity", "Activity lacks usable code and narrative text; skipped"));
                continue;
            }
            var detail = new LinkedHashMap<String, Object>();
            detail.put("code", hasCode ? toCodeableConcept(act.code(), txt) : Map.of("text", txt));
            detail.put("status", act.negated() ? "cancelled" : mapCarePlanActivityStatus(act.statusCode(), act.moodCode()));
            activities.add(Map.of("detail", detail));
            for (String sub : act.unmappedSubElements()) {
                unmapped.add(new LossReport.UnmappedItem(
                        act.xpath() + "/" + sub, sub, "Sub-element not mapped onto CarePlan.activity"));
            }
        }
        if (activities.isEmpty()) {
            return;
        }
        String fullUrl = uniqueUrn(usedUrns, docKey, "CarePlan", section.xpath());
        var res = new LinkedHashMap<String, Object>();
        res.put("resourceType", "CarePlan");
        var actIds = section.carePlanActivities().stream()
                .map(CcdExtract.CarePlanActivityData::elementId)
                .map(CdaToFhirMapper::toSourceIdentifier)
                .filter(java.util.Objects::nonNull)
                .toList();
        if (!actIds.isEmpty()) {
            res.put("identifier", actIds);
        }
        res.put("status", "active");
        res.put("intent", "plan");
        if (section.title() != null && !section.title().isBlank()) {
            res.put("title", section.title());
        }
        res.put("subject", Map.of("reference", patientFullUrl));
        res.put("activity", activities);

        addEntry(entries, fullUrl, "CarePlan", res, resourceCounts);
        provenanceTargets.add(Map.of("reference", fullUrl));
        mapped.add(new LossReport.MappedItem(section.xpath(), sectionLabel, "CarePlan", fullUrl));
    }

    private static void mapGoals(
            String docKey,
            CcdExtract ccd,
            CcdExtract.SectionData section,
            String patientFullUrl,
            Set<String> usedUrns,
            List<Map<String, Object>> entries,
            List<Map<String, Object>> provenanceTargets,
            Map<String, Integer> resourceCounts,
            List<LossReport.MappedItem> mapped,
            List<LossReport.UnmappedItem> unmapped) {
        if (patientFullUrl == null) {
            unmapped.add(new LossReport.UnmappedItem(
                    section.xpath(), "Goals section", "Skipped because Goal.subject requires a Patient"));
            return;
        }
        for (CcdExtract.GoalData g : section.goals()) {
            String txt = resolveNarrative(ccd, g.narrativeRef());
            boolean hasCode = g.code() != null && g.code().isUsable();
            if (!hasCode && (txt == null || txt.isBlank())) {
                unmapped.add(new LossReport.UnmappedItem(
                        g.xpath(), "Goal observation", "Goal lacks usable code and narrative text; skipped"));
                continue;
            }
            String key = g.elementId() != null ? g.elementId() : g.xpath();
            String fullUrl = uniqueUrn(usedUrns, docKey, "Goal", key);

            var res = new LinkedHashMap<String, Object>();
            res.put("resourceType", "Goal");
            putSourceIdentifier(res, g.elementId());
            res.put("lifecycleStatus", mapGoalLifecycleStatus(g.statusCode()));
            res.put("description", hasCode ? toCodeableConcept(g.code(), txt) : Map.of("text", txt));
            res.put("subject", Map.of("reference", patientFullUrl));

            var target = new LinkedHashMap<String, Object>();
            if (hasCode) {
                target.put("measure", toCodeableConcept(g.code(), null));
            }
            if (g.quantityValue() != null) {
                Map<String, Object> q = toQuantity(g.quantityValue(), g.quantityUnit(), g.xpath(), unmapped);
                if (q != null) {
                    target.put("detailQuantity", q);
                }
            } else if (g.rangeLowValue() != null || g.rangeHighValue() != null) {
                var range = new LinkedHashMap<String, Object>();
                if (g.rangeLowValue() != null) {
                    Map<String, Object> low = toQuantity(g.rangeLowValue(), g.rangeLowUnit(), g.xpath(), unmapped);
                    if (low != null) {
                        range.put("low", low);
                    }
                }
                if (g.rangeHighValue() != null) {
                    Map<String, Object> high = toQuantity(g.rangeHighValue(), g.rangeHighUnit(), g.xpath(), unmapped);
                    if (high != null) {
                        range.put("high", high);
                    }
                }
                if (!range.isEmpty()) {
                    target.put("detailRange", range);
                }
            } else if (g.valueCode() != null && g.valueCode().isUsable()) {
                target.put("detailCodeableConcept", toCodeableConcept(g.valueCode(), null));
            } else if (g.valueString() != null && !g.valueString().isBlank()) {
                target.put("detailString", g.valueString());
            }
            String dueDate = toFhirDate(g.targetDate());
            if (dueDate != null) {
                target.put("dueDate", dueDate);
            }
            if (target.size() > (hasCode ? 1 : 0)) {
                res.put("target", List.of(target));
            }

            addEntry(entries, fullUrl, "Goal", res, resourceCounts);
            provenanceTargets.add(Map.of("reference", fullUrl));
            mapped.add(new LossReport.MappedItem(g.xpath(), "Goal observation", "Goal", fullUrl));

            for (String sub : g.unmappedSubElements()) {
                unmapped.add(new LossReport.UnmappedItem(
                        g.xpath() + "/" + sub, sub, "Sub-element not mapped onto Goal"));
            }
        }
    }

    private static Map<String, Object> toQuantity(
            String rawValue, String unit, String xpath, List<LossReport.UnmappedItem> unmapped) {
        try {
            var q = new LinkedHashMap<String, Object>();
            q.put("value", new BigDecimal(rawValue));
            if (unit != null && !unit.isBlank()) {
                q.put("unit", unit);
            }
            return q;
        } catch (NumberFormatException e) {
            unmapped.add(new LossReport.UnmappedItem(xpath, "value", "Non-numeric quantity '" + rawValue + "' skipped"));
            return null;
        }
    }

    private static String mapGoalLifecycleStatus(String cdaStatus) {
        if (cdaStatus == null) {
            return "active";
        }
        return switch (cdaStatus.toLowerCase(Locale.ROOT)) {
            case "completed" -> "completed";
            case "aborted", "cancelled" -> "cancelled";
            case "suspended", "held" -> "on-hold";
            default -> "active";
        };
    }

    private static String mapEncounterStatus(String cdaStatus) {
        if (cdaStatus == null) {
            return "finished";
        }
        return switch (cdaStatus.toLowerCase(Locale.ROOT)) {
            case "active" -> "in-progress";
            case "aborted", "cancelled" -> "cancelled";
            default -> "finished";
        };
    }

    private static String mapCarePlanActivityStatus(String cdaStatus, String moodCode) {
        if ("INT".equalsIgnoreCase(moodCode) || "RQO".equalsIgnoreCase(moodCode)) {
            return "scheduled";
        }
        if (cdaStatus == null) {
            return "scheduled";
        }
        return switch (cdaStatus.toLowerCase(Locale.ROOT)) {
            case "completed" -> "completed";
            case "active" -> "in-progress";
            case "aborted", "cancelled" -> "cancelled";
            default -> "scheduled";
        };
    }

    private static Map<String, Object> buildDosage(
            CcdExtract.MedicationData med, String narrativeText, List<LossReport.UnmappedItem> unmapped) {
        var dosage = new LinkedHashMap<String, Object>();
        if (narrativeText != null && !narrativeText.isBlank()) {
            dosage.put("text", narrativeText);
        }
        if (med.routeCode() != null && med.routeCode().isUsable()) {
            dosage.put("route", toCodeableConcept(med.routeCode(), null));
        }
        if (med.doseValue() != null) {
            try {
                BigDecimal numeric = new BigDecimal(med.doseValue());
                var qty = new LinkedHashMap<String, Object>();
                qty.put("value", numeric);
                if (med.doseUnit() != null && !med.doseUnit().isBlank()) {
                    qty.put("unit", med.doseUnit());
                }
                dosage.put("doseAndRate", List.of(Map.of("doseQuantity", qty)));
            } catch (NumberFormatException e) {
                unmapped.add(new LossReport.UnmappedItem(
                        med.xpath() + "/doseQuantity",
                        "doseQuantity",
                        "Non-numeric doseQuantity value '" + med.doseValue() + "' skipped"));
            }
        }
        return dosage.isEmpty() ? null : dosage;
    }

    private static Map<String, Object> buildProvenance(
            CcdExtract ccd, List<Map<String, Object>> targets, List<LossReport.UnmappedItem> unmapped) {
        String recorded = toFhirInstant(ccd.effectiveTime());
        if (recorded == null) {
            recorded = "1970-01-01T00:00:00Z";
            unmapped.add(new LossReport.UnmappedItem(
                    "/ClinicalDocument/effectiveTime",
                    "ClinicalDocument/effectiveTime",
                    "Missing or unparseable document effectiveTime; Provenance.recorded defaulted to 1970-01-01T00:00:00Z"));
        }

        var agents = new ArrayList<Map<String, Object>>();
        for (CcdExtract.AuthorData author : ccd.authors()) {
            String display = (author.name() != null && !author.name().isBlank())
                    ? author.name()
                    : author.organization();
            var agent = new LinkedHashMap<String, Object>();
            agent.put("type", codingConcept(
                    "http://terminology.hl7.org/CodeSystem/provenance-participant-type", "author", "Author"));
            agent.put("who", Map.of("display", display));
            agents.add(agent);
        }
        var assembler = new LinkedHashMap<String, Object>();
        assembler.put("type", codingConcept(
                "http://terminology.hl7.org/CodeSystem/provenance-participant-type", "assembler", "Assembler"));
        assembler.put("who", Map.of("display", Cli.TOOL_NAME + " " + Cli.TOOL_VERSION));
        agents.add(assembler);

        var what = new LinkedHashMap<String, Object>();
        Map<String, Object> docId = toFhirIdentifier(ccd.documentIdRoot(), ccd.documentIdExtension());
        if (docId != null) {
            what.put("identifier", docId);
        }
        what.put("display", "HL7 CDA ClinicalDocument (" + ccd.documentIdFormatted() + ")");

        var entity = new LinkedHashMap<String, Object>();
        entity.put("role", "source");
        entity.put("what", what);

        var prov = new LinkedHashMap<String, Object>();
        prov.put("resourceType", "Provenance");
        prov.put("target", targets);
        prov.put("recorded", recorded);
        prov.put("agent", agents);
        prov.put("entity", List.of(entity));
        return prov;
    }

    private static void addEntry(
            List<Map<String, Object>> entries,
            String fullUrl,
            String resourceType,
            Map<String, Object> resource,
            Map<String, Integer> resourceCounts) {
        var entry = new LinkedHashMap<String, Object>();
        entry.put("fullUrl", fullUrl);
        entry.put("resource", resource);
        entry.put("request", Map.of("method", "POST", "url", resourceType));
        entries.add(entry);
        resourceCounts.merge(resourceType, 1, Integer::sum);
    }

    private static String uniqueUrn(Set<String> used, String docKey, String resourceType, String elementKey) {
        String candidate = DeterministicUuid.urn(docKey, resourceType, elementKey);
        if (used.add(candidate)) {
            return candidate;
        }
        int suffix = 2;
        while (true) {
            String disambiguated = DeterministicUuid.urn(docKey, resourceType, elementKey + "#" + suffix);
            if (used.add(disambiguated)) {
                return disambiguated;
            }
            suffix++;
        }
    }

    private static void putSourceIdentifier(Map<String, Object> resource, String elementId) {
        Map<String, Object> id = toSourceIdentifier(elementId);
        if (id != null) {
            resource.put("identifier", List.of(id));
        }
    }

    private static Map<String, Object> toSourceIdentifier(String elementId) {
        if (elementId == null || elementId.isBlank()) {
            return null;
        }
        int sep = elementId.indexOf('^');
        String root = sep >= 0 ? elementId.substring(0, sep) : elementId;
        String ext = sep >= 0 ? elementId.substring(sep + 1) : null;
        return toFhirIdentifier(root, ext);
    }

    private static String identifierKey(CcdExtract.IdentifierData id) {
        if (id.root() != null && id.extension() != null) {
            return id.root() + "^" + id.extension();
        }
        return id.root() != null ? id.root() : id.extension();
    }

    private static Map<String, Object> toFhirIdentifier(String root, String extension) {
        boolean hasRoot = root != null && !root.isBlank();
        boolean hasExt = extension != null && !extension.isBlank();
        if (!hasRoot && !hasExt) {
            return null;
        }
        var id = new LinkedHashMap<String, Object>();
        if (hasRoot && hasExt) {
            String system = toSystemUri(root);
            if (system != null) {
                id.put("system", system);
            }
            id.put("value", extension);
        } else if (hasRoot) {
            if (UUID_PATTERN.matcher(root).matches()) {
                id.put("system", "urn:ietf:rfc:3986");
                id.put("value", "urn:uuid:" + root.toLowerCase(Locale.ROOT));
            } else if (OID_PATTERN.matcher(root).matches()) {
                id.put("system", "urn:ietf:rfc:3986");
                id.put("value", "urn:oid:" + root);
            } else if (root.contains(":")) {
                id.put("system", "urn:ietf:rfc:3986");
                id.put("value", root);
            } else {
                id.put("value", root);
            }
        } else {
            id.put("value", extension);
        }
        return id;
    }

    private static Map<String, Object> toContactPoint(CcdExtract.TelecomData t) {
        String raw = t.value();
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        String system;
        String value;
        if (lower.startsWith("tel:")) {
            system = "phone";
            value = raw.substring(4).trim();
        } else if (lower.startsWith("mailto:")) {
            system = "email";
            value = raw.substring(7).trim();
        } else if (lower.startsWith("fax:")) {
            system = "fax";
            value = raw.substring(4).trim();
        } else {
            system = "other";
            value = raw.trim();
        }
        if (value.isBlank()) {
            return null;
        }
        var cp = new LinkedHashMap<String, Object>();
        cp.put("system", system);
        cp.put("value", value);
        if (t.use() != null) {
            String use = switch (t.use().toUpperCase(Locale.ROOT)) {
                case "HP", "H", "HV" -> "home";
                case "WP" -> "work";
                case "MC" -> "mobile";
                case "TMP" -> "temp";
                default -> null;
            };
            if (use != null) {
                cp.put("use", use);
            }
        }
        return cp;
    }

    private static Map<String, Object> toCodeableConcept(CcdExtract.CodingData coding, String text) {
        var cc = new LinkedHashMap<String, Object>();
        if (coding != null && coding.isUsable()) {
            var c = new LinkedHashMap<String, Object>();
            String system = toSystemUri(coding.codeSystem());
            if (system != null) {
                c.put("system", system);
            }
            c.put("code", coding.code());
            if (coding.displayName() != null && !coding.displayName().isBlank()) {
                c.put("display", coding.displayName());
            }
            cc.put("coding", List.of(c));
        }
        if (text != null && !text.isBlank()) {
            cc.put("text", text);
        } else if (coding != null && coding.displayName() != null && !coding.displayName().isBlank()) {
            cc.put("text", coding.displayName());
        }
        return cc;
    }

    private static Map<String, Object> codingConcept(String system, String code, String display) {
        var c = new LinkedHashMap<String, Object>();
        c.put("system", system);
        c.put("code", code);
        if (display != null) {
            c.put("display", display);
        }
        return Map.of("coding", List.of(c));
    }

    static String toSystemUri(String oidOrUri) {
        if (oidOrUri == null || oidOrUri.isBlank()) {
            return null;
        }
        if (OID_TO_URI.containsKey(oidOrUri)) {
            return OID_TO_URI.get(oidOrUri);
        }
        if (OID_PATTERN.matcher(oidOrUri).matches()) {
            return "urn:oid:" + oidOrUri;
        }
        if (UUID_PATTERN.matcher(oidOrUri).matches()) {
            return "urn:uuid:" + oidOrUri.toLowerCase(Locale.ROOT);
        }
        if (oidOrUri.contains(":")) {
            return oidOrUri;
        }
        return null;
    }

    static String toFhirDate(String cdaTs) {
        if (cdaTs == null || cdaTs.isBlank()) {
            return null;
        }
        Matcher m = CDA_TS.matcher(cdaTs.trim());
        if (!m.matches()) {
            return null;
        }
        String y = m.group(1);
        String mo = m.group(2);
        String d = m.group(3);
        if (mo == null) {
            return y;
        }
        if (d == null) {
            return y + "-" + mo;
        }
        return y + "-" + mo + "-" + d;
    }

    static String toFhirDateTime(String cdaTs) {
        if (cdaTs == null || cdaTs.isBlank()) {
            return null;
        }
        Matcher m = CDA_TS.matcher(cdaTs.trim());
        if (!m.matches()) {
            return null;
        }
        String y = m.group(1);
        String mo = m.group(2);
        String d = m.group(3);
        String hh = m.group(4);
        String mm = m.group(5);
        String ss = m.group(6);
        String tz = m.group(7);
        if (mo == null) {
            return y;
        }
        if (d == null) {
            return y + "-" + mo;
        }
        if (hh != null && mm != null && tz != null) {
            String sec = ss != null ? ss : "00";
            return y + "-" + mo + "-" + d + "T" + hh + ":" + mm + ":" + sec + formatTz(tz);
        }
        // FHIR R4 dateTime requires a timezone whenever time is included; truncate to date if TZ is missing.
        return y + "-" + mo + "-" + d;
    }

    static String toFhirInstant(String cdaTs) {
        if (cdaTs == null || cdaTs.isBlank()) {
            return null;
        }
        Matcher m = CDA_TS.matcher(cdaTs.trim());
        if (!m.matches() || m.group(2) == null || m.group(3) == null) {
            return null;
        }
        String y = m.group(1);
        String mo = m.group(2);
        String d = m.group(3);
        String hh = m.group(4) != null ? m.group(4) : "00";
        String mm = m.group(5) != null ? m.group(5) : "00";
        String ss = m.group(6) != null ? m.group(6) : "00";
        String tz = m.group(7) != null ? formatTz(m.group(7)) : "Z";
        return y + "-" + mo + "-" + d + "T" + hh + ":" + mm + ":" + ss + tz;
    }

    private static String formatTz(String tz) {
        if ("Z".equals(tz)) {
            return "Z";
        }
        return tz.substring(0, 3) + ":" + tz.substring(3, 5);
    }

    private static String mapGender(String code) {
        return switch (code.toUpperCase(Locale.ROOT)) {
            case "M" -> "male";
            case "F" -> "female";
            case "UN", "UND" -> "other";
            default -> "unknown";
        };
    }

    private static String mapConditionClinicalStatus(String concernStatus, boolean hasAbatement) {
        if (hasAbatement) {
            return "resolved";
        }
        if (concernStatus == null) {
            return "active";
        }
        return switch (concernStatus.toLowerCase(Locale.ROOT)) {
            case "completed" -> "resolved";
            case "aborted", "suspended" -> "inactive";
            default -> "active";
        };
    }

    private static String mapAllergyClinicalStatus(String concernStatus) {
        if (concernStatus == null) {
            return "active";
        }
        return switch (concernStatus.toLowerCase(Locale.ROOT)) {
            case "completed" -> "resolved";
            case "aborted", "suspended" -> "inactive";
            default -> "active";
        };
    }

    private static String mapAllergyType(CcdExtract.CodingData assertionType) {
        if (assertionType == null || !assertionType.isUsable()) {
            return null;
        }
        return switch (assertionType.code()) {
            case "419199007", "416098002", "414285001", "419511003" -> "allergy";
            case "59037007", "235719002", "418038007" -> "intolerance";
            default -> null;
        };
    }

    private static String mapAllergyCategory(CcdExtract.CodingData assertionType) {
        if (assertionType == null || !assertionType.isUsable()) {
            return null;
        }
        return switch (assertionType.code()) {
            case "416098002", "59037007", "419511003" -> "medication";
            case "414285001", "235719002" -> "food";
            case "419199007" -> "environment";
            default -> null;
        };
    }

    private static String mapReactionSeverity(String snomedCode) {
        if (snomedCode == null) {
            return null;
        }
        return switch (snomedCode) {
            case "255604002" -> "mild";
            case "6736007" -> "moderate";
            case "24484000" -> "severe";
            default -> null;
        };
    }

    private static String mapMedStatus(String cdaStatus) {
        if (cdaStatus == null) {
            return "unknown";
        }
        return switch (cdaStatus.toLowerCase(Locale.ROOT)) {
            case "active" -> "active";
            case "completed" -> "completed";
            case "aborted", "cancelled" -> "stopped";
            case "new", "held" -> "intended";
            default -> "unknown";
        };
    }

    private static String resolveNarrative(CcdExtract ccd, String refId) {
        if (refId == null) {
            return null;
        }
        return ccd.narrativeTextById().get(refId);
    }

    private static void putIfNonBlank(Map<String, Object> map, String key, String value) {
        if (value != null && !value.isBlank()) {
            map.put(key, value);
        }
    }
}
