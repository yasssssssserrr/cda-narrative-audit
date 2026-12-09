package de.ibourk.cda.map;

import de.ibourk.cda.CdaParseException;
import de.ibourk.cda.CdaXmlParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Hardened DOM extractor for CDA R2 -> FHIR R4 mapping.
 *
 * <p>Enforces the same XXE/DTD protections, 10 MiB size limit, and CDA root check as {@link CdaXmlParser},
 * then extracts a pure domain {@link CcdExtract} free of DOM types.
 */
public final class CdaClinicalExtractor {

    public static final String LOINC_PROBLEMS = "11450-4";
    public static final String LOINC_ALLERGIES = "48765-2";
    public static final String LOINC_MEDICATIONS = "10160-0";
    public static final String LOINC_IMMUNIZATIONS = "11369-6";
    public static final String LOINC_VITAL_SIGNS = "8716-3";
    public static final String LOINC_RESULTS = "30954-2";
    public static final String LOINC_PROCEDURES = "47519-4";
    public static final String LOINC_ENCOUNTERS = "46240-8";
    public static final String LOINC_SOCIAL_HISTORY = "29762-2";
    public static final String LOINC_FAMILY_HISTORY = "10157-6";
    public static final String LOINC_CARE_PLAN = "18776-5";
    public static final String LOINC_HEALTH_CONCERNS = "75310-3";
    public static final String LOINC_GOALS = "61146-7";
    public static final String LOINC_INTERVENTIONS = "62387-6";
    public static final String LOINC_HEALTH_STATUS_OUTCOMES = "11383-7";

    private static final Set<String> MAPPED_HEADER_ELEMENTS = Set.of(
            "realmCode", "typeId", "templateId", "id", "code", "title", "effectiveTime",
            "confidentialityCode", "languageCode", "recordTarget", "author", "component");
    private static final Set<String> MAPPED_PATIENT_ROLE_CHILDREN = Set.of("id", "addr", "telecom", "patient");
    private static final Set<String> MAPPED_PATIENT_CHILDREN = Set.of("name", "administrativeGenderCode", "birthTime");

    private final long maxBytes;

    public CdaClinicalExtractor() {
        this(CdaXmlParser.DEFAULT_MAX_BYTES);
    }

    public CdaClinicalExtractor(long maxBytes) {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive");
        }
        this.maxBytes = maxBytes;
    }

    public CcdExtract extract(Path path) throws CdaParseException, IOException {
        long size = Files.size(path);
        if (size > maxBytes) {
            throw new CdaParseException(
                    "File size (%d bytes) exceeds limit of %d bytes".formatted(size, maxBytes));
        }
        byte[] bytes = Files.readAllBytes(path);
        return extract(new ByteArrayInputStream(bytes));
    }

    public CcdExtract extract(InputStream in) throws CdaParseException, IOException {
        byte[] bytes = readBounded(in, maxBytes);
        Document doc = parseHardenedDom(bytes);
        Element root = doc.getDocumentElement();
        if (root == null || !"ClinicalDocument".equals(root.getLocalName())
                || !CdaXmlParser.CDA_NAMESPACE.equals(root.getNamespaceURI())) {
            String found = root == null ? "<none>" : "<" + root.getLocalName() + "> (xmlns='" + root.getNamespaceURI() + "')";
            throw new CdaParseException(
                    "Not an HL7 CDA document: expected ClinicalDocument in namespace "
                            + CdaXmlParser.CDA_NAMESPACE + ", found " + found);
        }

        Element idEl = firstChild(root, "id");
        String docRoot = idEl != null ? attr(idEl, "root") : null;
        String docExt = idEl != null ? attr(idEl, "extension") : null;
        String docTitle = textOf(firstChild(root, "title"));
        Element docCodeEl = firstChild(root, "code");
        String docCode = docCodeEl != null ? attr(docCodeEl, "code") : null;
        Element effEl = firstChild(root, "effectiveTime");
        String effTime = effEl != null ? attr(effEl, "value") : null;

        CcdExtract.PatientData patient = extractPatient(root);
        List<CcdExtract.AuthorData> authors = extractAuthors(root);
        List<CcdExtract.HeaderItem> unmappedHeaders = extractUnmappedHeaders(root);
        Map<String, String> narrativeById = indexNarrativeIds(root);
        List<CcdExtract.SectionData> sections = extractSections(root);

        return new CcdExtract(
                docRoot, docExt, docTitle, docCode, effTime,
                patient, authors, unmappedHeaders, narrativeById, sections);
    }

    private static CcdExtract.PatientData extractPatient(Element root) {
        Element recordTarget = firstChild(root, "recordTarget");
        if (recordTarget == null) {
            return null;
        }
        Element role = firstChild(recordTarget, "patientRole");
        if (role == null) {
            return null;
        }
        var identifiers = new ArrayList<CcdExtract.IdentifierData>();
        for (Element id : directChildren(role, "id")) {
            if (!hasAttr(id, "nullFlavor")) {
                identifiers.add(new CcdExtract.IdentifierData(attr(id, "root"), attr(id, "extension")));
            }
        }
        var telecoms = new ArrayList<CcdExtract.TelecomData>();
        for (Element tel : directChildren(role, "telecom")) {
            if (!hasAttr(tel, "nullFlavor") && hasAttr(tel, "value")) {
                telecoms.add(new CcdExtract.TelecomData(attr(tel, "value"), attr(tel, "use")));
            }
        }
        var addresses = new ArrayList<CcdExtract.AddressData>();
        for (Element addr : directChildren(role, "addr")) {
            if (!hasAttr(addr, "nullFlavor")) {
                var lines = directChildren(addr, "streetAddressLine").stream()
                        .map(CdaClinicalExtractor::textOf)
                        .filter(s -> !s.isBlank())
                        .toList();
                addresses.add(new CcdExtract.AddressData(
                        lines,
                        textOf(firstChild(addr, "city")),
                        textOf(firstChild(addr, "state")),
                        textOf(firstChild(addr, "postalCode")),
                        textOf(firstChild(addr, "country"))));
            }
        }

        var names = new ArrayList<CcdExtract.NameData>();
        String gender = null;
        String birthTime = null;
        var unmappedFields = new ArrayList<String>();

        for (Element child : directChildElements(role)) {
            if (!MAPPED_PATIENT_ROLE_CHILDREN.contains(child.getLocalName())) {
                unmappedFields.add(child.getLocalName());
            }
        }

        Element patientEl = firstChild(role, "patient");
        if (patientEl != null) {
            for (Element nameEl : directChildren(patientEl, "name")) {
                if (!hasAttr(nameEl, "nullFlavor")) {
                    String family = textOf(firstChild(nameEl, "family"));
                    List<String> given = directChildren(nameEl, "given").stream()
                            .map(CdaClinicalExtractor::textOf).filter(s -> !s.isBlank()).toList();
                    List<String> prefix = directChildren(nameEl, "prefix").stream()
                            .map(CdaClinicalExtractor::textOf).filter(s -> !s.isBlank()).toList();
                    List<String> suffix = directChildren(nameEl, "suffix").stream()
                            .map(CdaClinicalExtractor::textOf).filter(s -> !s.isBlank()).toList();
                    if (!family.isBlank() || !given.isEmpty()) {
                        names.add(new CcdExtract.NameData(family, given, prefix, suffix));
                    }
                }
            }
            Element genderEl = firstChild(patientEl, "administrativeGenderCode");
            if (genderEl != null && !hasAttr(genderEl, "nullFlavor")) {
                gender = attr(genderEl, "code");
            }
            Element birthEl = firstChild(patientEl, "birthTime");
            if (birthEl != null && !hasAttr(birthEl, "nullFlavor")) {
                birthTime = attr(birthEl, "value");
            }
            for (Element child : directChildElements(patientEl)) {
                if (!MAPPED_PATIENT_CHILDREN.contains(child.getLocalName())) {
                    unmappedFields.add("patient/" + child.getLocalName());
                }
            }
        }

        return new CcdExtract.PatientData(
                xpathOf(role), List.copyOf(identifiers), List.copyOf(names),
                gender, birthTime, List.copyOf(telecoms), List.copyOf(addresses), List.copyOf(unmappedFields));
    }

    private static List<CcdExtract.AuthorData> extractAuthors(Element root) {
        var authors = new ArrayList<CcdExtract.AuthorData>();
        for (Element author : directChildren(root, "author")) {
            Element assigned = firstChild(author, "assignedAuthor");
            if (assigned == null) {
                continue;
            }
            String personName = null;
            Element person = firstChild(assigned, "assignedPerson");
            if (person != null) {
                Element nameEl = firstChild(person, "name");
                if (nameEl != null) {
                    personName = collapseWhitespace(nameEl.getTextContent());
                }
            }
            String orgName = null;
            Element org = firstChild(assigned, "representedOrganization");
            if (org != null) {
                orgName = textOf(firstChild(org, "name"));
            }
            if ((personName != null && !personName.isBlank()) || (orgName != null && !orgName.isBlank())) {
                authors.add(new CcdExtract.AuthorData(personName, orgName, xpathOf(author)));
            }
        }
        return List.copyOf(authors);
    }

    private static List<CcdExtract.HeaderItem> extractUnmappedHeaders(Element root) {
        var items = new ArrayList<CcdExtract.HeaderItem>();
        for (Element child : directChildElements(root)) {
            if (!MAPPED_HEADER_ELEMENTS.contains(child.getLocalName())) {
                items.add(new CcdExtract.HeaderItem(
                        child.getLocalName(),
                        xpathOf(child),
                        "CDA header element <" + child.getLocalName() + "> is not mapped to a FHIR resource"));
            }
        }
        return List.copyOf(items);
    }

    private static Map<String, String> indexNarrativeIds(Element root) {
        var map = new LinkedHashMap<String, String>();
        NodeList sections = root.getElementsByTagNameNS(CdaXmlParser.CDA_NAMESPACE, "section");
        for (int i = 0; i < sections.getLength(); i++) {
            Element section = (Element) sections.item(i);
            Element text = firstChild(section, "text");
            if (text != null) {
                collectIds(text, map);
            }
        }
        return Map.copyOf(map);
    }

    private static void collectIds(Element el, Map<String, String> out) {
        String id = attr(el, "ID");
        if (id != null && !id.isBlank()) {
            String txt = collapseWhitespace(el.getTextContent());
            if (!txt.isBlank()) {
                out.putIfAbsent(id, txt);
            }
        }
        for (Element child : directChildElements(el)) {
            collectIds(child, out);
        }
    }

    private static List<CcdExtract.SectionData> extractSections(Element root) {
        var result = new ArrayList<CcdExtract.SectionData>();
        Element component = firstChild(root, "component");
        if (component == null) {
            return List.of();
        }
        Element body = firstChild(component, "structuredBody");
        if (body == null) {
            return List.of();
        }
        for (Element comp : directChildren(body, "component")) {
            Element section = firstChild(comp, "section");
            if (section == null) {
                continue;
            }
            Element codeEl = firstChild(section, "code");
            String loinc = codeEl != null ? attr(codeEl, "code") : "";
            String title = textOf(firstChild(section, "title"));
            List<Element> entries = directChildren(section, "entry");

            List<CcdExtract.ProblemData> problems =
                    (LOINC_PROBLEMS.equals(loinc) || LOINC_HEALTH_CONCERNS.equals(loinc))
                    ? extractProblems(entries) : List.of();
            List<CcdExtract.AllergyData> allergies = LOINC_ALLERGIES.equals(loinc)
                    ? extractAllergies(entries) : List.of();
            List<CcdExtract.MedicationData> medications = LOINC_MEDICATIONS.equals(loinc)
                    ? extractMedications(entries) : List.of();
            List<CcdExtract.ImmunizationData> immunizations = LOINC_IMMUNIZATIONS.equals(loinc)
                    ? extractImmunizations(entries) : List.of();
            List<CcdExtract.ObservationData> observations =
                    (LOINC_VITAL_SIGNS.equals(loinc) || LOINC_RESULTS.equals(loinc)
                            || LOINC_SOCIAL_HISTORY.equals(loinc) || LOINC_HEALTH_STATUS_OUTCOMES.equals(loinc))
                    ? extractObservations(entries) : List.of();
            List<CcdExtract.ProcedureData> procedures = LOINC_PROCEDURES.equals(loinc)
                    ? extractProcedures(entries) : List.of();
            List<CcdExtract.EncounterData> encounters = LOINC_ENCOUNTERS.equals(loinc)
                    ? extractEncounters(entries) : List.of();
            List<CcdExtract.FamilyHistoryData> familyHistories = LOINC_FAMILY_HISTORY.equals(loinc)
                    ? extractFamilyHistories(entries) : List.of();
            List<CcdExtract.CarePlanActivityData> carePlanActivities =
                    (LOINC_CARE_PLAN.equals(loinc) || LOINC_INTERVENTIONS.equals(loinc))
                    ? extractCarePlanActivities(entries) : List.of();
            List<CcdExtract.GoalData> goals = LOINC_GOALS.equals(loinc)
                    ? extractGoals(entries) : List.of();

            result.add(new CcdExtract.SectionData(
                    loinc, title, xpathOf(section), entries.size(),
                    problems, allergies, medications, immunizations, observations, procedures,
                    encounters, familyHistories, carePlanActivities, goals));
        }
        return List.copyOf(result);
    }

    private static List<CcdExtract.ProblemData> extractProblems(List<Element> entries) {
        var problems = new ArrayList<CcdExtract.ProblemData>();
        for (Element entry : entries) {
            // Standard C-CDA: entry/act/entryRelationship/observation; also support direct entry/observation.
            Element act = firstChild(entry, "act");
            if (act != null) {
                String concernStatus = statusCodeOf(act);
                List<Element> rels = directChildren(act, "entryRelationship");
                for (Element rel : rels) {
                    Element obs = firstChild(rel, "observation");
                    if (obs != null && !hasTemplateId(obs, "2.16.840.1.113883.10.20.22.4.143")) {
                        problems.add(extractProblemObs(obs, concernStatus));
                    }
                }
            } else {
                Element obs = firstChild(entry, "observation");
                if (obs != null) {
                    problems.add(extractProblemObs(obs, statusCodeOf(obs)));
                }
            }
        }
        return List.copyOf(problems);
    }

    private static CcdExtract.ProblemData extractProblemObs(Element obs, String concernStatus) {
        Element val = firstChild(obs, "value");
        CcdExtract.CodingData valueCode = codingOf(val);
        String ref = referenceOf(firstChild(obs, "text"));
        if (ref == null && val != null) {
            ref = referenceOf(firstChild(val, "originalText"));
        }
        Element eff = firstChild(obs, "effectiveTime");
        String onset = eff != null ? attr(firstChild(eff, "low"), "value") : null;
        if (onset == null && eff != null) {
            onset = attr(eff, "value");
        }
        String abatement = eff != null ? attr(firstChild(eff, "high"), "value") : null;
        boolean negated = "true".equalsIgnoreCase(attr(obs, "negationInd"));

        var unmapped = new ArrayList<String>();
        for (Element child : directChildElements(obs)) {
            String n = child.getLocalName();
            if (!Set.of("templateId", "id", "code", "text", "statusCode", "effectiveTime", "value").contains(n)) {
                unmapped.add(n);
            }
        }

        return new CcdExtract.ProblemData(
                idStringOf(firstChild(obs, "id")),
                xpathOf(obs),
                concernStatus,
                negated,
                valueCode,
                ref,
                onset,
                abatement,
                List.copyOf(unmapped));
    }

    private static List<CcdExtract.AllergyData> extractAllergies(List<Element> entries) {
        var allergies = new ArrayList<CcdExtract.AllergyData>();
        for (Element entry : entries) {
            Element act = firstChild(entry, "act");
            if (act != null) {
                String concernStatus = statusCodeOf(act);
                for (Element rel : directChildren(act, "entryRelationship")) {
                    Element obs = firstChild(rel, "observation");
                    if (obs != null) {
                        allergies.add(extractAllergyObs(obs, concernStatus));
                    }
                }
            } else {
                Element obs = firstChild(entry, "observation");
                if (obs != null) {
                    allergies.add(extractAllergyObs(obs, statusCodeOf(obs)));
                }
            }
        }
        return List.copyOf(allergies);
    }

    private static CcdExtract.AllergyData extractAllergyObs(Element obs, String concernStatus) {
        CcdExtract.CodingData assertionType = codingOf(firstChild(obs, "value"));
        CcdExtract.CodingData substance = null;
        String substanceRef = null;
        for (Element part : directChildren(obs, "participant")) {
            Element role = firstChild(part, "participantRole");
            Element entity = role != null ? firstChild(role, "playingEntity") : null;
            Element codeEl = entity != null ? firstChild(entity, "code") : null;
            if (codeEl != null) {
                substance = codingOf(codeEl);
                substanceRef = referenceOf(firstChild(codeEl, "originalText"));
                break;
            }
        }
        String ref = substanceRef != null ? substanceRef : referenceOf(firstChild(obs, "text"));
        Element eff = firstChild(obs, "effectiveTime");
        String onset = eff != null ? attr(firstChild(eff, "low"), "value") : null;
        boolean negated = "true".equalsIgnoreCase(attr(obs, "negationInd"));

        var reactions = new ArrayList<CcdExtract.ReactionData>();
        var unmapped = new ArrayList<String>();
        for (Element rel : directChildren(obs, "entryRelationship")) {
            Element subObs = firstChild(rel, "observation");
            if ("MFST".equals(attr(rel, "typeCode")) && subObs != null) {
                CcdExtract.CodingData manifest = codingOf(firstChild(subObs, "value"));
                String sevCode = findSeverityCode(subObs);
                if (manifest != null && manifest.isUsable()) {
                    reactions.add(new CcdExtract.ReactionData(manifest, sevCode));
                }
            } else {
                unmapped.add("entryRelationship[@typeCode='" + attr(rel, "typeCode") + "']");
            }
        }
        for (Element child : directChildElements(obs)) {
            String n = child.getLocalName();
            if (!Set.of("templateId", "id", "code", "text", "statusCode", "effectiveTime",
                    "value", "participant", "entryRelationship").contains(n)) {
                unmapped.add(n);
            }
        }

        return new CcdExtract.AllergyData(
                idStringOf(firstChild(obs, "id")),
                xpathOf(obs),
                concernStatus,
                negated,
                assertionType,
                substance,
                ref,
                onset,
                List.copyOf(reactions),
                List.copyOf(unmapped));
    }

    private static String findSeverityCode(Element reactionObs) {
        for (Element rel : directChildren(reactionObs, "entryRelationship")) {
            Element sevObs = firstChild(rel, "observation");
            if (sevObs != null) {
                Element codeEl = firstChild(sevObs, "code");
                if (codeEl != null && "SEV".equals(attr(codeEl, "code"))) {
                    Element val = firstChild(sevObs, "value");
                    return val != null ? attr(val, "code") : null;
                }
            }
        }
        return null;
    }

    private static List<CcdExtract.MedicationData> extractMedications(List<Element> entries) {
        var meds = new ArrayList<CcdExtract.MedicationData>();
        for (Element entry : entries) {
            Element sbadm = firstChild(entry, "substanceAdministration");
            if (sbadm == null) {
                continue;
            }
            String status = statusCodeOf(sbadm);
            boolean negated = "true".equalsIgnoreCase(attr(sbadm, "negationInd"));

            CcdExtract.CodingData productCode = null;
            String productName = null;
            String ref = referenceOf(firstChild(sbadm, "text"));
            Element consumable = firstChild(sbadm, "consumable");
            Element mfgProd = consumable != null ? firstChild(consumable, "manufacturedProduct") : null;
            Element material = mfgProd != null ? firstChild(mfgProd, "manufacturedMaterial") : null;
            if (material != null) {
                Element codeEl = firstChild(material, "code");
                if (codeEl != null) {
                    productCode = codingOf(codeEl);
                    if (ref == null) {
                        ref = referenceOf(firstChild(codeEl, "originalText"));
                    }
                }
                productName = textOf(firstChild(material, "name"));
            }

            String start = null;
            String end = null;
            String point = null;
            for (Element eff : directChildren(sbadm, "effectiveTime")) {
                Element low = firstChild(eff, "low");
                Element high = firstChild(eff, "high");
                if (low != null || high != null) {
                    start = low != null ? attr(low, "value") : null;
                    end = high != null ? attr(high, "value") : null;
                    break;
                } else if (hasAttr(eff, "value") && point == null) {
                    point = attr(eff, "value");
                }
            }

            CcdExtract.CodingData route = codingOf(firstChild(sbadm, "routeCode"));
            Element doseEl = firstChild(sbadm, "doseQuantity");
            String doseValue = (doseEl != null && !hasAttr(doseEl, "nullFlavor")) ? attr(doseEl, "value") : null;
            String doseUnit = (doseEl != null && !hasAttr(doseEl, "nullFlavor")) ? attr(doseEl, "unit") : null;

            var unmapped = new ArrayList<String>();
            for (Element child : directChildElements(sbadm)) {
                String n = child.getLocalName();
                if (!Set.of("templateId", "id", "text", "statusCode", "effectiveTime",
                        "routeCode", "doseQuantity", "consumable").contains(n)) {
                    unmapped.add(n);
                }
            }

            meds.add(new CcdExtract.MedicationData(
                    idStringOf(firstChild(sbadm, "id")),
                    xpathOf(sbadm),
                    status,
                    negated,
                    productCode,
                    productName,
                    ref,
                    start,
                    end,
                    point,
                    route,
                    doseValue,
                    doseUnit,
                    List.copyOf(unmapped)));
        }
        return List.copyOf(meds);
    }

    private static List<CcdExtract.ImmunizationData> extractImmunizations(List<Element> entries) {
        var imms = new ArrayList<CcdExtract.ImmunizationData>();
        for (Element entry : entries) {
            Element sbadm = firstChild(entry, "substanceAdministration");
            if (sbadm == null) {
                continue;
            }
            String status = statusCodeOf(sbadm);
            boolean negated = "true".equalsIgnoreCase(attr(sbadm, "negationInd"));

            CcdExtract.CodingData vaccineCode = null;
            String vaccineName = null;
            String lotNumber = null;
            String ref = referenceOf(firstChild(sbadm, "text"));
            Element consumable = firstChild(sbadm, "consumable");
            Element mfgProd = consumable != null ? firstChild(consumable, "manufacturedProduct") : null;
            Element material = mfgProd != null ? firstChild(mfgProd, "manufacturedMaterial") : null;
            if (material != null) {
                Element codeEl = firstChild(material, "code");
                if (codeEl != null) {
                    vaccineCode = codingOf(codeEl);
                    if (ref == null) {
                        ref = referenceOf(firstChild(codeEl, "originalText"));
                    }
                }
                vaccineName = textOf(firstChild(material, "name"));
                lotNumber = textOf(firstChild(material, "lotNumberText"));
            }

            Element eff = firstChild(sbadm, "effectiveTime");
            String occurrence = eff != null ? attr(eff, "value") : null;
            if (occurrence == null && eff != null) {
                occurrence = attr(firstChild(eff, "low"), "value");
            }

            CcdExtract.CodingData route = codingOf(firstChild(sbadm, "routeCode"));
            Element doseEl = firstChild(sbadm, "doseQuantity");
            String doseValue = (doseEl != null && !hasAttr(doseEl, "nullFlavor")) ? attr(doseEl, "value") : null;
            String doseUnit = (doseEl != null && !hasAttr(doseEl, "nullFlavor")) ? attr(doseEl, "unit") : null;

            var unmapped = new ArrayList<String>();
            for (Element child : directChildElements(sbadm)) {
                String n = child.getLocalName();
                if (!Set.of("templateId", "id", "text", "statusCode", "effectiveTime",
                        "routeCode", "doseQuantity", "consumable").contains(n)) {
                    unmapped.add(n);
                }
            }

            imms.add(new CcdExtract.ImmunizationData(
                    idStringOf(firstChild(sbadm, "id")),
                    xpathOf(sbadm),
                    status,
                    negated,
                    vaccineCode,
                    vaccineName,
                    lotNumber,
                    ref,
                    occurrence,
                    route,
                    doseValue,
                    doseUnit,
                    List.copyOf(unmapped)));
        }
        return List.copyOf(imms);
    }

    private static List<CcdExtract.ObservationData> extractObservations(List<Element> entries) {
        var obsList = new ArrayList<CcdExtract.ObservationData>();
        for (Element entry : entries) {
            Element organizer = firstChild(entry, "organizer");
            if (organizer != null) {
                Element orgEff = firstChild(organizer, "effectiveTime");
                String fallbackTime = orgEff != null
                        ? (attr(orgEff, "value") != null ? attr(orgEff, "value") : attr(firstChild(orgEff, "low"), "value"))
                        : null;
                for (Element comp : directChildren(organizer, "component")) {
                    Element obs = firstChild(comp, "observation");
                    if (obs != null) {
                        obsList.add(extractObservation(obs, fallbackTime));
                    }
                }
            } else {
                Element obs = firstChild(entry, "observation");
                if (obs != null) {
                    obsList.add(extractObservation(obs, null));
                }
            }
        }
        return List.copyOf(obsList);
    }

    private static CcdExtract.ObservationData extractObservation(Element obs, String fallbackTime) {
        Element codeEl = firstChild(obs, "code");
        CcdExtract.CodingData code = codingOf(codeEl);
        String ref = referenceOf(firstChild(obs, "text"));
        if (ref == null && codeEl != null) {
            ref = referenceOf(firstChild(codeEl, "originalText"));
        }
        Element eff = firstChild(obs, "effectiveTime");
        String effTime = eff != null ? attr(eff, "value") : null;
        if (effTime == null && eff != null) {
            effTime = attr(firstChild(eff, "low"), "value");
        }
        if (effTime == null) {
            effTime = fallbackTime;
        }

        Element val = firstChild(obs, "value");
        String xsiType = val != null ? val.getAttributeNS("http://www.w3.org/2001/XMLSchema-instance", "type") : null;
        String valueType = xsiType != null && xsiType.contains(":") ? xsiType.substring(xsiType.indexOf(':') + 1) : xsiType;
        String qtyVal = null;
        String qtyUnit = null;
        CcdExtract.CodingData valCode = null;
        String valStr = null;
        if (val != null && !hasAttr(val, "nullFlavor")) {
            if ("PQ".equals(valueType) || (valueType == null && hasAttr(val, "value"))) {
                qtyVal = attr(val, "value");
                qtyUnit = attr(val, "unit");
                valueType = "PQ";
            } else if ("CD".equals(valueType) || "CE".equals(valueType) || "CV".equals(valueType) || hasAttr(val, "code")) {
                valCode = codingOf(val);
                valueType = "CD";
            } else {
                String txt = textOf(val);
                if (!txt.isBlank()) {
                    valStr = txt;
                    valueType = "ST";
                }
            }
        }

        CcdExtract.CodingData interp = codingOf(firstChild(obs, "interpretationCode"));
        String refRangeText = null;
        Element rr = firstChild(obs, "referenceRange");
        Element obsRange = rr != null ? firstChild(rr, "observationRange") : null;
        if (obsRange != null) {
            String txt = textOf(firstChild(obsRange, "text"));
            if (!txt.isBlank()) {
                refRangeText = txt;
            }
        }

        var unmapped = new ArrayList<String>();
        for (Element child : directChildElements(obs)) {
            String n = child.getLocalName();
            if (!Set.of("templateId", "id", "code", "text", "statusCode", "effectiveTime",
                    "value", "interpretationCode", "referenceRange").contains(n)) {
                unmapped.add(n);
            }
        }

        return new CcdExtract.ObservationData(
                idStringOf(firstChild(obs, "id")),
                xpathOf(obs),
                statusCodeOf(obs),
                code,
                ref,
                effTime,
                valueType,
                qtyVal,
                qtyUnit,
                valCode,
                valStr,
                interp,
                refRangeText,
                List.copyOf(unmapped));
    }

    private static List<CcdExtract.ProcedureData> extractProcedures(List<Element> entries) {
        var procs = new ArrayList<CcdExtract.ProcedureData>();
        for (Element entry : entries) {
            Element act = firstChild(entry, "procedure");
            if (act == null) {
                act = firstChild(entry, "act");
            }
            if (act == null) {
                act = firstChild(entry, "observation");
            }
            if (act == null) {
                continue;
            }
            Element codeEl = firstChild(act, "code");
            CcdExtract.CodingData code = codingOf(codeEl);
            String ref = referenceOf(firstChild(act, "text"));
            if (ref == null && codeEl != null) {
                ref = referenceOf(firstChild(codeEl, "originalText"));
            }
            Element eff = firstChild(act, "effectiveTime");
            String start = eff != null ? attr(firstChild(eff, "low"), "value") : null;
            String end = eff != null ? attr(firstChild(eff, "high"), "value") : null;
            String point = eff != null ? attr(eff, "value") : null;
            CcdExtract.CodingData site = codingOf(firstChild(act, "targetSiteCode"));
            boolean negated = "true".equalsIgnoreCase(attr(act, "negationInd"));

            var unmapped = new ArrayList<String>();
            for (Element child : directChildElements(act)) {
                String n = child.getLocalName();
                if (!Set.of("templateId", "id", "code", "text", "statusCode", "effectiveTime", "targetSiteCode").contains(n)) {
                    unmapped.add(n);
                }
            }

            procs.add(new CcdExtract.ProcedureData(
                    idStringOf(firstChild(act, "id")),
                    xpathOf(act),
                    statusCodeOf(act),
                    negated,
                    code,
                    ref,
                    start,
                    end,
                    point,
                    site,
                    List.copyOf(unmapped)));
        }
        return List.copyOf(procs);
    }

    private static List<CcdExtract.EncounterData> extractEncounters(List<Element> entries) {
        var list = new ArrayList<CcdExtract.EncounterData>();
        for (Element entry : entries) {
            Element enc = firstChild(entry, "encounter");
            if (enc == null) {
                continue;
            }
            Element codeEl = firstChild(enc, "code");
            CcdExtract.CodingData code = codingOf(codeEl);
            String ref = referenceOf(firstChild(enc, "text"));
            if (ref == null && codeEl != null) {
                ref = referenceOf(firstChild(codeEl, "originalText"));
            }
            Element eff = firstChild(enc, "effectiveTime");
            String start = eff != null ? attr(firstChild(eff, "low"), "value") : null;
            String end = eff != null ? attr(firstChild(eff, "high"), "value") : null;
            String point = eff != null ? attr(eff, "value") : null;

            var unmapped = new ArrayList<String>();
            for (Element child : directChildElements(enc)) {
                String n = child.getLocalName();
                if (!Set.of("templateId", "id", "code", "text", "statusCode", "effectiveTime").contains(n)) {
                    unmapped.add(n);
                }
            }
            list.add(new CcdExtract.EncounterData(
                    idStringOf(firstChild(enc, "id")),
                    xpathOf(enc),
                    statusCodeOf(enc),
                    code,
                    ref,
                    start,
                    end,
                    point,
                    List.copyOf(unmapped)));
        }
        return List.copyOf(list);
    }

    private static List<CcdExtract.FamilyHistoryData> extractFamilyHistories(List<Element> entries) {
        var list = new ArrayList<CcdExtract.FamilyHistoryData>();
        for (Element entry : entries) {
            Element org = firstChild(entry, "organizer");
            if (org == null) {
                continue;
            }
            Element subj = firstChild(org, "subject");
            Element relSubj = subj != null ? firstChild(subj, "relatedSubject") : null;
            CcdExtract.CodingData relCode = relSubj != null ? codingOf(firstChild(relSubj, "code")) : null;

            var conditions = new ArrayList<CcdExtract.FamilyConditionData>();
            for (Element comp : directChildren(org, "component")) {
                Element obs = firstChild(comp, "observation");
                if (obs == null) {
                    continue;
                }
                Element val = firstChild(obs, "value");
                CcdExtract.CodingData condCode = codingOf(val);
                String ref = referenceOf(firstChild(obs, "text"));
                if (ref == null && val != null) {
                    ref = referenceOf(firstChild(val, "originalText"));
                }
                boolean negated = "true".equalsIgnoreCase(attr(obs, "negationInd"));
                var obsUnmapped = new ArrayList<String>();
                for (Element child : directChildElements(obs)) {
                    String n = child.getLocalName();
                    if (!Set.of("templateId", "id", "code", "text", "statusCode", "value").contains(n)) {
                        obsUnmapped.add(n);
                    }
                }
                if ((condCode != null && condCode.isUsable()) || ref != null) {
                    conditions.add(new CcdExtract.FamilyConditionData(
                            xpathOf(obs), negated, condCode, ref, List.copyOf(obsUnmapped)));
                }
            }

            var unmapped = new ArrayList<String>();
            for (Element child : directChildElements(org)) {
                String n = child.getLocalName();
                if (!Set.of("templateId", "id", "statusCode", "subject", "component").contains(n)) {
                    unmapped.add(n);
                }
            }
            list.add(new CcdExtract.FamilyHistoryData(
                    idStringOf(firstChild(org, "id")),
                    xpathOf(org),
                    statusCodeOf(org),
                    relCode,
                    List.copyOf(conditions),
                    List.copyOf(unmapped)));
        }
        return List.copyOf(list);
    }

    private static List<CcdExtract.CarePlanActivityData> extractCarePlanActivities(List<Element> entries) {
        var list = new ArrayList<CcdExtract.CarePlanActivityData>();
        for (Element entry : entries) {
            Element act = firstClinicalAct(entry);
            if (act == null) {
                continue;
            }
            if (hasTemplateId(act, "2.16.840.1.113883.10.20.22.4.146")
                    || hasTemplateId(act, "2.16.840.1.113883.10.20.22.4.131")) {
                boolean extractedNested = false;
                for (Element rel : directChildren(act, "entryRelationship")) {
                    Element inner = firstClinicalAct(rel);
                    if (inner != null && !hasTemplateId(inner, "2.16.840.1.113883.10.20.22.4.129")) {
                        list.add(toCarePlanActivity(inner));
                        extractedNested = true;
                    }
                }
                if (!extractedNested) {
                    list.add(toCarePlanActivity(act));
                }
            } else {
                list.add(toCarePlanActivity(act));
            }
        }
        return List.copyOf(list);
    }

    private static Element firstClinicalAct(Element parent) {
        for (String tag : List.of("observation", "act", "procedure", "encounter", "substanceAdministration", "supply")) {
            Element child = firstChild(parent, tag);
            if (child != null) {
                return child;
            }
        }
        return null;
    }

    private static CcdExtract.CarePlanActivityData toCarePlanActivity(Element act) {
        Element codeEl = firstChild(act, "code");
        CcdExtract.CodingData code = codingOf(codeEl);
        String ref = referenceOf(firstChild(act, "text"));
        if (ref == null && codeEl != null) {
            ref = referenceOf(firstChild(codeEl, "originalText"));
        }
        boolean negated = "true".equalsIgnoreCase(attr(act, "negationInd"));
        var unmapped = new ArrayList<String>();
        for (Element child : directChildElements(act)) {
            String n = child.getLocalName();
            if (!Set.of("templateId", "id", "code", "text", "statusCode").contains(n)) {
                unmapped.add(n);
            }
        }
        return new CcdExtract.CarePlanActivityData(
                idStringOf(firstChild(act, "id")),
                xpathOf(act),
                attr(act, "moodCode"),
                statusCodeOf(act),
                negated,
                code,
                ref,
                List.copyOf(unmapped));
    }

    private static List<CcdExtract.GoalData> extractGoals(List<Element> entries) {
        var list = new ArrayList<CcdExtract.GoalData>();
        for (Element entry : entries) {
            Element obs = firstChild(entry, "observation");
            if (obs == null) {
                continue;
            }
            Element codeEl = firstChild(obs, "code");
            CcdExtract.CodingData code = codingOf(codeEl);
            String ref = referenceOf(firstChild(obs, "text"));
            if (ref == null && codeEl != null) {
                ref = referenceOf(firstChild(codeEl, "originalText"));
            }
            Element eff = firstChild(obs, "effectiveTime");
            String targetDate = eff != null ? attr(eff, "value") : null;
            if (targetDate == null && eff != null) {
                targetDate = attr(firstChild(eff, "high"), "value");
            }
            if (targetDate == null && eff != null) {
                targetDate = attr(firstChild(eff, "low"), "value");
            }

            Element val = firstChild(obs, "value");
            String valType = val != null ? val.getAttributeNS("http://www.w3.org/2001/XMLSchema-instance", "type") : null;
            if (valType != null && valType.contains(":")) {
                valType = valType.substring(valType.indexOf(':') + 1);
            }
            String qVal = null;
            String qUnit = null;
            String lowVal = null;
            String lowUnit = null;
            String highVal = null;
            String highUnit = null;
            CcdExtract.CodingData valCode = null;
            String valStr = null;
            if (val != null && !hasAttr(val, "nullFlavor")) {
                if ("PQ".equals(valType) || attr(val, "value") != null) {
                    qVal = attr(val, "value");
                    qUnit = attr(val, "unit");
                } else if ("IVL_PQ".equals(valType)) {
                    Element low = firstChild(val, "low");
                    Element high = firstChild(val, "high");
                    if (low != null && !hasAttr(low, "nullFlavor")) {
                        lowVal = attr(low, "value");
                        lowUnit = attr(low, "unit");
                    }
                    if (high != null && !hasAttr(high, "nullFlavor")) {
                        highVal = attr(high, "value");
                        highUnit = attr(high, "unit");
                    }
                } else if ("CD".equals(valType) || "CE".equals(valType) || hasAttr(val, "code")) {
                    valCode = codingOf(val);
                } else {
                    valStr = textOf(val);
                }
            }

            var unmapped = new ArrayList<String>();
            for (Element child : directChildElements(obs)) {
                String n = child.getLocalName();
                if (!Set.of("templateId", "id", "code", "text", "statusCode", "effectiveTime", "value").contains(n)) {
                    unmapped.add(n);
                }
            }

            list.add(new CcdExtract.GoalData(
                    idStringOf(firstChild(obs, "id")),
                    xpathOf(obs),
                    statusCodeOf(obs),
                    code,
                    ref,
                    targetDate,
                    valType,
                    qVal,
                    qUnit,
                    lowVal,
                    lowUnit,
                    highVal,
                    highUnit,
                    valCode,
                    valStr,
                    List.copyOf(unmapped)));
        }
        return List.copyOf(list);
    }

    private static boolean hasTemplateId(Element el, String root) {
        for (Element tid : directChildren(el, "templateId")) {
            if (root.equals(attr(tid, "root"))) {
                return true;
            }
        }
        return false;
    }

    private static Document parseHardenedDom(byte[] bytes) throws CdaParseException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");

            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler() {
                @Override
                public void error(org.xml.sax.SAXParseException e) throws SAXException {
                    throw e;
                }

                @Override
                public void fatalError(org.xml.sax.SAXParseException e) throws SAXException {
                    throw e;
                }
            });
            return builder.parse(new ByteArrayInputStream(bytes));
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("XML parser configuration failed", e);
        } catch (SAXException | IOException e) {
            throw new CdaParseException("Malformed or disallowed XML: " + e.getMessage(), 0, e);
        }
    }

    private static byte[] readBounded(InputStream in, long maxBytes) throws CdaParseException, IOException {
        var out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new CdaParseException("Input exceeds size limit of " + maxBytes + " bytes");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static CcdExtract.CodingData codingOf(Element el) {
        if (el == null) {
            return null;
        }
        return new CcdExtract.CodingData(
                attr(el, "code"),
                attr(el, "codeSystem"),
                attr(el, "displayName"),
                hasAttr(el, "nullFlavor"));
    }

    private static String referenceOf(Element textOrOriginalText) {
        if (textOrOriginalText == null) {
            return null;
        }
        Element ref = firstChild(textOrOriginalText, "reference");
        if (ref == null) {
            return null;
        }
        String val = attr(ref, "value");
        return (val != null && val.startsWith("#") && val.length() > 1) ? val.substring(1) : null;
    }

    private static String statusCodeOf(Element el) {
        Element st = firstChild(el, "statusCode");
        return st != null ? attr(st, "code") : null;
    }

    private static String idStringOf(Element idEl) {
        if (idEl == null || hasAttr(idEl, "nullFlavor")) {
            return null;
        }
        String root = attr(idEl, "root");
        String ext = attr(idEl, "extension");
        if (root != null && !root.isBlank() && ext != null && !ext.isBlank()) {
            return root + "^" + ext;
        }
        return (root != null && !root.isBlank()) ? root : ext;
    }

    private static Element firstChild(Element parent, String localName) {
        if (parent == null) {
            return null;
        }
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && localName.equals(e.getLocalName())
                    && CdaXmlParser.CDA_NAMESPACE.equals(e.getNamespaceURI())) {
                return e;
            }
        }
        return null;
    }

    private static List<Element> directChildren(Element parent, String localName) {
        var list = new ArrayList<Element>();
        if (parent == null) {
            return list;
        }
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && localName.equals(e.getLocalName())
                    && CdaXmlParser.CDA_NAMESPACE.equals(e.getNamespaceURI())) {
                list.add(e);
            }
        }
        return list;
    }

    private static List<Element> directChildElements(Element parent) {
        var list = new ArrayList<Element>();
        if (parent == null) {
            return list;
        }
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e) {
                list.add(e);
            }
        }
        return list;
    }

    private static String attr(Element el, String name) {
        if (el == null || !el.hasAttribute(name)) {
            return null;
        }
        String val = el.getAttribute(name);
        return val.isBlank() ? null : val.trim();
    }

    private static boolean hasAttr(Element el, String name) {
        return attr(el, name) != null;
    }

    private static String textOf(Element el) {
        return el == null ? "" : collapseWhitespace(el.getTextContent());
    }

    private static String collapseWhitespace(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim();
    }

    private static String xpathOf(Element el) {
        var parts = new ArrayList<String>();
        Node cur = el;
        while (cur instanceof Element e) {
            String name = e.getLocalName();
            int index = 1;
            int totalSame = 0;
            Node parent = e.getParentNode();
            if (parent instanceof Element pe) {
                for (Node sib = pe.getFirstChild(); sib != null; sib = sib.getNextSibling()) {
                    if (sib instanceof Element se && name.equals(se.getLocalName())) {
                        totalSame++;
                        if (se == e) {
                            index = totalSame;
                        }
                    }
                }
            }
            parts.add(totalSame > 1 ? name + "[" + index + "]" : name);
            cur = parent;
        }
        var sb = new StringBuilder();
        for (int i = parts.size() - 1; i >= 0; i--) {
            sb.append('/').append(parts.get(i));
        }
        return sb.toString();
    }
}
