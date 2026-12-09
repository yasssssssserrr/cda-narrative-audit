package de.ibourk.cda.map;

import java.util.List;
import java.util.Map;

/**
 * Pure domain representation of the C-CDA CCD header and clinical entries extracted for FHIR R4 mapping.
 * Contains no XML, DOM, IO, or HAPI types.
 */
public record CcdExtract(
        String documentIdRoot,
        String documentIdExtension,
        String documentTitle,
        String documentCode,
        String effectiveTime,
        PatientData patient,
        List<AuthorData> authors,
        List<HeaderItem> unmappedHeaderElements,
        Map<String, String> narrativeTextById,
        List<SectionData> sections) {

    public String documentIdFormatted() {
        boolean hasRoot = documentIdRoot != null && !documentIdRoot.isBlank();
        boolean hasExt = documentIdExtension != null && !documentIdExtension.isBlank();
        if (hasRoot && hasExt) {
            return documentIdRoot + "^" + documentIdExtension;
        }
        if (hasRoot) {
            return documentIdRoot;
        }
        return hasExt ? documentIdExtension : "unknown-document";
    }

    public record IdentifierData(String root, String extension) {
    }

    public record CodingData(String code, String codeSystem, String displayName, boolean nullFlavor) {
        public boolean isUsable() {
            return !nullFlavor && code != null && !code.isBlank();
        }
    }

    public record NameData(String family, List<String> given, List<String> prefix, List<String> suffix) {
    }

    public record AddressData(List<String> lines, String city, String state, String postalCode, String country) {
    }

    public record TelecomData(String value, String use) {
    }

    public record PatientData(
            String xpath,
            List<IdentifierData> identifiers,
            List<NameData> names,
            String genderCode,
            String birthTime,
            List<TelecomData> telecoms,
            List<AddressData> addresses,
            List<String> unmappedFields) {
    }

    public record AuthorData(String name, String organization, String xpath) {
    }

    public record HeaderItem(String name, String xpath, String reason) {
    }

    public record SectionData(
            String loincCode,
            String title,
            String xpath,
            int entryCount,
            List<ProblemData> problems,
            List<AllergyData> allergies,
            List<MedicationData> medications,
            List<ImmunizationData> immunizations,
            List<ObservationData> observations,
            List<ProcedureData> procedures,
            List<EncounterData> encounters,
            List<FamilyHistoryData> familyHistories,
            List<CarePlanActivityData> carePlanActivities,
            List<GoalData> goals) {
    }

    public record ProblemData(
            String elementId,
            String xpath,
            String concernStatus,
            boolean negated,
            CodingData valueCode,
            String narrativeRef,
            String onsetTime,
            String abatementTime,
            List<String> unmappedSubElements) {
    }

    public record ReactionData(CodingData manifestation, String severityCode) {
    }

    public record AllergyData(
            String elementId,
            String xpath,
            String concernStatus,
            boolean negated,
            CodingData assertionType,
            CodingData substanceCode,
            String narrativeRef,
            String onsetTime,
            List<ReactionData> reactions,
            List<String> unmappedSubElements) {
    }

    public record MedicationData(
            String elementId,
            String xpath,
            String statusCode,
            boolean negated,
            CodingData productCode,
            String productName,
            String narrativeRef,
            String effectiveStart,
            String effectiveEnd,
            String effectivePoint,
            CodingData routeCode,
            String doseValue,
            String doseUnit,
            List<String> unmappedSubElements) {
    }

    public record ImmunizationData(
            String elementId,
            String xpath,
            String statusCode,
            boolean negated,
            CodingData vaccineCode,
            String vaccineName,
            String lotNumber,
            String narrativeRef,
            String occurrenceTime,
            CodingData routeCode,
            String doseValue,
            String doseUnit,
            List<String> unmappedSubElements) {
    }

    public record ObservationData(
            String elementId,
            String xpath,
            String statusCode,
            CodingData code,
            String narrativeRef,
            String effectiveTime,
            String valueType,
            String quantityValue,
            String quantityUnit,
            CodingData valueCode,
            String valueString,
            CodingData interpretationCode,
            String referenceRangeText,
            List<String> unmappedSubElements) {
    }

    public record ProcedureData(
            String elementId,
            String xpath,
            String statusCode,
            boolean negated,
            CodingData code,
            String narrativeRef,
            String performedStart,
            String performedEnd,
            String performedPoint,
            CodingData bodySiteCode,
            List<String> unmappedSubElements) {
    }

    public record EncounterData(
            String elementId,
            String xpath,
            String statusCode,
            CodingData code,
            String narrativeRef,
            String startTime,
            String endTime,
            String pointTime,
            List<String> unmappedSubElements) {
    }

    public record FamilyConditionData(
            String xpath,
            boolean negated,
            CodingData code,
            String narrativeRef,
            List<String> unmappedSubElements) {
    }

    public record FamilyHistoryData(
            String elementId,
            String xpath,
            String statusCode,
            CodingData relationshipCode,
            List<FamilyConditionData> conditions,
            List<String> unmappedSubElements) {
    }

    public record CarePlanActivityData(
            String elementId,
            String xpath,
            String moodCode,
            String statusCode,
            boolean negated,
            CodingData code,
            String narrativeRef,
            List<String> unmappedSubElements) {
    }

    public record GoalData(
            String elementId,
            String xpath,
            String statusCode,
            CodingData code,
            String narrativeRef,
            String targetDate,
            String valueType,
            String quantityValue,
            String quantityUnit,
            String rangeLowValue,
            String rangeLowUnit,
            String rangeHighValue,
            String rangeHighUnit,
            CodingData valueCode,
            String valueString,
            List<String> unmappedSubElements) {
    }
}
