package de.ibourk.cda.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.DefaultProfileValidationSupport;
import ca.uhn.fhir.validation.FhirValidator;
import ca.uhn.fhir.validation.ResultSeverityEnum;
import ca.uhn.fhir.validation.SingleValidationMessage;
import ca.uhn.fhir.validation.ValidationResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.ibourk.cda.CdaParseException;
import de.ibourk.cda.Cli;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.hl7.fhir.common.hapi.validation.support.CommonCodeSystemsTerminologyService;
import org.hl7.fhir.common.hapi.validation.support.InMemoryTerminologyServerValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.UnknownCodeSystemWarningValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.common.hapi.validation.validator.FhirInstanceValidator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests the Phase 2 C-CDA CCD -> FHIR R4 transaction Bundle mapper, deterministic urn:uuid IDs,
 * Provenance linkage, loss report completeness, XXE/size-limit hardening, and HAPI FHIR R4 validation.
 */
class CdaToFhirMapperTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern URN_UUID = Pattern.compile(
            "^urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");

    private static FhirValidator fhirValidator;

    @BeforeAll
    static void initValidator() {
        FhirContext ctx = FhirContext.forR4();
        var unknownTx = new UnknownCodeSystemWarningValidationSupport(ctx);
        unknownTx.setNonExistentCodeSystemSeverity(
                UnknownCodeSystemWarningValidationSupport.IssueSeverity.WARNING);

        var chain = new ValidationSupportChain(
                new DefaultProfileValidationSupport(ctx),
                new CommonCodeSystemsTerminologyService(ctx),
                new InMemoryTerminologyServerValidationSupport(ctx),
                unknownTx);
        var instanceValidator = new FhirInstanceValidator(chain);
        instanceValidator.setErrorForUnknownProfiles(true);

        fhirValidator = ctx.newValidator();
        fhirValidator.registerValidatorModule(instanceValidator);
    }

    @Test
    void mapsHl7CcdaR21CcdAndValidatesWithHapiFhir() throws Exception {
        var extractor = new CdaClinicalExtractor();
        CcdExtract ccd = extractor.extract(Path.of("samples/corpus/hl7-ccda-r21-ccd.xml"));

        CdaToFhirMapper.MappingResult run1 = CdaToFhirMapper.map("samples/corpus/hl7-ccda-r21-ccd.xml", ccd);
        CdaToFhirMapper.MappingResult run2 = CdaToFhirMapper.map("samples/corpus/hl7-ccda-r21-ccd.xml", ccd);

        // Deterministic across runs.
        assertEquals(run1.bundleJson(), run2.bundleJson());

        // Validate against HAPI FHIR R4.
        assertValidFhirR4(run1.bundleJson());

        JsonNode bundle = JSON.readTree(run1.bundleJson());
        assertEquals("Bundle", bundle.get("resourceType").asText());
        assertEquals("transaction", bundle.get("type").asText());

        // Every entry has a deterministic UUID v5 urn:uuid fullUrl.
        for (JsonNode entry : bundle.get("entry")) {
            String fullUrl = entry.get("fullUrl").asText();
            assertTrue(URN_UUID.matcher(fullUrl).matches(), "Expected UUID v5 urn:uuid, got: " + fullUrl);
        }

        LossReport loss = run1.lossReport();
        assertEquals(1, loss.resourcesGenerated().get("Patient"));
        assertTrue(loss.resourcesGenerated().get("Condition") >= 1);
        assertTrue(loss.resourcesGenerated().get("AllergyIntolerance") >= 1);
        assertTrue(loss.resourcesGenerated().get("MedicationStatement") >= 1);
        assertTrue(loss.resourcesGenerated().get("Immunization") >= 1);
        assertTrue(loss.resourcesGenerated().get("Observation") >= 1);
        assertTrue(loss.resourcesGenerated().get("Procedure") >= 1);
        assertTrue(loss.resourcesGenerated().get("Encounter") >= 1);
        assertTrue(loss.resourcesGenerated().get("FamilyMemberHistory") >= 1);
        assertTrue(loss.resourcesGenerated().get("CarePlan") >= 1);
        assertEquals(1, loss.resourcesGenerated().get("Provenance"));

        // Loss report explicitly marks conversion lossy and lists remaining unmapped sections.
        JsonNode lossJson = JSON.readTree(loss.toJson());
        assertFalse(lossJson.get("summary").get("lossless").asBoolean());
        assertTrue(loss.unmapped().stream().anyMatch(u -> u.cdaElement().contains("ADVANCE DIRECTIVES")));
        assertTrue(loss.unmapped().stream().anyMatch(u -> u.cdaElement().contains("INSURANCE PROVIDERS")));

        // Provenance references ClinicalDocument.id and every mapped clinical resource.
        JsonNode provenance = findByType(bundle, "Provenance");
        assertEquals("source", provenance.get("entity").get(0).get("role").asText());
        assertTrue(provenance.get("entity").get(0).get("what").get("display").asText()
                .contains("2.16.840.1.113883.19.5.99999.1^TT988"));
        assertEquals(bundle.get("entry").size() - 1, provenance.get("target").size());

        // Semantic regression checks on Bundle contents.
        assertSemanticBundleContents(bundle, "urn:oid:2.16.840.1.113883.4.1", "444222222");
        assertHasObservation(bundle, "718-7", 13.2, "g/dL");
        assertHasObservation(bundle, "6690-2", 6.7, "10*9/L");
        JsonNode encounter = findByType(bundle, "Encounter");
        assertEquals("AMB", encounter.get("class").get("code").asText());
        assertEquals("99213", encounter.get("type").get(0).get("coding").get(0).get("code").asText());
        assertEquals("urn:uuid:2a620155-9d11-439e-92b3-5d9815ff4de8",
                encounter.get("identifier").get(0).get("value").asText());
        assertTrue(loss.unmapped().stream().anyMatch(u ->
                u.cdaXpath().equals("/ClinicalDocument/component/structuredBody/component[1]/section")
                        && u.cdaElement().contains("42348-3")));
        assertTrue(loss.unmapped().stream().anyMatch(u ->
                u.cdaXpath().equals("/ClinicalDocument/component/structuredBody/component[5]/section")
                        && u.cdaElement().contains("47420-5")));
        assertTrue(loss.unmapped().stream().anyMatch(u ->
                u.cdaXpath().equals("/ClinicalDocument/component/structuredBody/component[7]/section")
                        && u.cdaElement().contains("46264-8")));
    }

    @Test
    void mapsOncCuresSummaryOfCareAndValidatesWithHapiFhir() throws Exception {
        var extractor = new CdaClinicalExtractor();
        CcdExtract ccd = extractor.extract(Path.of("samples/corpus/onc-cures-summary-of-care.xml"));
        CdaToFhirMapper.MappingResult result = CdaToFhirMapper.map("samples/corpus/onc-cures-summary-of-care.xml", ccd);

        assertValidFhirR4(result.bundleJson());
        assertEquals(1, result.lossReport().resourcesGenerated().get("Patient"));
        assertEquals(1, result.lossReport().resourcesGenerated().get("Provenance"));
        assertTrue(result.lossReport().resourcesGenerated().get("Condition") >= 1);
        assertTrue(result.lossReport().resourcesGenerated().get("AllergyIntolerance") >= 1);
        assertTrue(result.lossReport().resourcesGenerated().get("MedicationStatement") >= 1);
        assertTrue(result.lossReport().resourcesGenerated().get("Immunization") >= 1);
        assertTrue(result.lossReport().resourcesGenerated().get("Observation") >= 1);
        assertTrue(result.lossReport().resourcesGenerated().get("Procedure") >= 1);
        assertTrue(result.lossReport().resourcesGenerated().get("Encounter") >= 1);
        assertTrue(result.lossReport().resourcesGenerated().get("CarePlan") >= 1);
        assertTrue(result.lossReport().unmapped().size() >= 5);
    }

    @Test
    void mapsSyntheticElgaImmunizationAndValidatesWithHapiFhir() throws Exception {
        var extractor = new CdaClinicalExtractor();
        CcdExtract ccd = extractor.extract(Path.of("samples/synthetic/elga-eimpfpass-synthetic.xml"));
        CdaToFhirMapper.MappingResult result = CdaToFhirMapper.map("samples/synthetic/elga-eimpfpass-synthetic.xml", ccd);

        assertValidFhirR4(result.bundleJson());
        assertEquals(1, result.lossReport().resourcesGenerated().get("Patient"));
        assertEquals(1, result.lossReport().resourcesGenerated().get("Immunization"));
        assertEquals(1, result.lossReport().resourcesGenerated().get("Provenance"));
    }

    @Test
    void mapsBroaderCcdaCorpusDocumentsAndValidatesWithHapiFhir() throws Exception {
        var extractor = new CdaClinicalExtractor();
        for (String path : List.of(
                "samples/corpus/hl7-ccda-r21-care-plan.xml",
                "samples/corpus/hl7-ccda-r21-history-and-physical.xml",
                "samples/corpus/hl7-ccda-r21-transfer-summary.xml",
                "samples/corpus/onc-cures-inpatient-ccd.xml")) {
            CcdExtract ccd = extractor.extract(Path.of(path));
            CdaToFhirMapper.MappingResult result = CdaToFhirMapper.map(path, ccd);
            assertValidFhirR4(result.bundleJson());
            assertEquals(1, result.lossReport().resourcesGenerated().get("Patient"), path);
            assertEquals(1, result.lossReport().resourcesGenerated().get("Provenance"), path);
        }

        // Care Plan document-specific sections (Health Concerns, Goals, Interventions, Outcomes) are mapped and validated.
        CcdExtract cp = extractor.extract(Path.of("samples/corpus/hl7-ccda-r21-care-plan.xml"));
        CdaToFhirMapper.MappingResult cpResult = CdaToFhirMapper.map("samples/corpus/hl7-ccda-r21-care-plan.xml", cp);
        LossReport cpLoss = cpResult.lossReport();
        assertTrue(cpLoss.resourcesGenerated().getOrDefault("Condition", 0) >= 1, "Health Concerns -> Condition");
        assertTrue(cpLoss.resourcesGenerated().getOrDefault("Goal", 0) >= 1, "Goals -> Goal");
        assertTrue(cpLoss.resourcesGenerated().getOrDefault("CarePlan", 0) >= 1, "Interventions -> CarePlan");
        assertTrue(cpLoss.resourcesGenerated().getOrDefault("Observation", 0) >= 1, "Outcomes -> Observation");
        JsonNode cpBundle = JSON.readTree(cpResult.bundleJson());
        assertSemanticBundleContents(cpBundle, "urn:oid:2.16.840.1.113883.4.1", "444222222");
        assertHasObservation(cpBundle, "44616-1", 95.0, "%");
        JsonNode goal = findByType(cpBundle, "Goal");
        assertEquals("urn:uuid:3700b3b0-fbed-11e2-b778-0800200c9a66",
                goal.get("identifier").get(0).get("value").asText());
        assertEquals(92, goal.get("target").get(0).get("detailRange").get("low").get("value").asInt());
        assertTrue(cpLoss.unmapped().stream().anyMatch(u -> u.cdaXpath().equals("/ClinicalDocument/setId")));
        assertTrue(cpLoss.unmapped().stream().anyMatch(u -> u.cdaXpath().equals("/ClinicalDocument/custodian")));
    }

    @Test
    void mapsSyntheticCcdWithEdgeCasesAndValidatesWithHapiFhir() throws Exception {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <ClinicalDocument xmlns="urn:hl7-org:v3" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
                  <id root="2.16.840.1.113883.19.5.1" extension="syn-ccd-42"/>
                  <code code="34133-9" codeSystem="2.16.840.1.113883.6.1" displayName="CCD"/>
                  <title>Synthetic CCD</title>
                  <effectiveTime value="202612091430+0100"/>
                  <recordTarget>
                    <patientRole>
                      <id root="2.16.840.1.113883.19.5.1" extension="pat-99"/>
                      <addr>
                        <streetAddressLine>Musterstrasse 1</streetAddressLine>
                        <city>Vienna</city>
                        <postalCode>1010</postalCode>
                        <country>AT</country>
                      </addr>
                      <telecom use="HP" value="tel:+43-1-5550100"/>
                      <telecom use="WP" value="mailto:max@example.org"/>
                      <patient>
                        <name><given>Max</given><family>Mustermann</family></name>
                        <administrativeGenderCode code="M" codeSystem="2.16.840.1.113883.5.1"/>
                        <birthTime value="19800512"/>
                        <raceCode code="UNK" nullFlavor="UNK"/>
                      </patient>
                    </patientRole>
                  </recordTarget>
                  <author>
                    <time value="20261209"/>
                    <assignedAuthor>
                      <id root="1.2.3"/>
                      <assignedPerson><name><given>Anna</given><family>Berger</family></name></assignedPerson>
                    </assignedAuthor>
                  </author>
                  <custodian><assignedCustodian><representedCustodianOrganization><id root="1.2.3"/></representedCustodianOrganization></assignedCustodian></custodian>
                  <component><structuredBody>
                    <component><section>
                      <code code="11450-4" codeSystem="2.16.840.1.113883.6.1" displayName="Problems"/>
                      <title>Problems</title>
                      <text><content ID="p1">Asthma</content></text>
                      <entry>
                        <act classCode="ACT" moodCode="EVN">
                          <statusCode code="completed"/>
                          <entryRelationship typeCode="SUBJ">
                            <observation classCode="OBS" moodCode="EVN">
                              <id root="2.16.840.1.113883.19.5.1" extension="prob-1"/>
                              <text><reference value="#p1"/></text>
                              <effectiveTime><low value="20200101"/><high value="20240601"/></effectiveTime>
                              <value xsi:type="CD" code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                            </observation>
                          </entryRelationship>
                        </act>
                      </entry>
                      <entry>
                        <observation classCode="OBS" moodCode="EVN">
                          <id root="2.16.840.1.113883.19.5.1" extension="prob-null"/>
                          <value xsi:type="CD" nullFlavor="UNK"/>
                        </observation>
                      </entry>
                    </section></component>
                    <component><section>
                      <code code="48765-2" codeSystem="2.16.840.1.113883.6.1" displayName="Allergies"/>
                      <title>Allergies</title>
                      <text><content ID="a1">Penicillin allergy</content></text>
                      <entry>
                        <observation classCode="OBS" moodCode="EVN">
                          <id root="2.16.840.1.113883.19.5.1" extension="alg-1"/>
                          <statusCode code="active"/>
                          <text><reference value="#a1"/></text>
                          <value xsi:type="CD" code="416098002" codeSystem="2.16.840.1.113883.6.96" displayName="Drug allergy"/>
                          <participant typeCode="CSM"><participantRole><playingEntity>
                            <code code="7980" codeSystem="2.16.840.1.113883.6.88" displayName="Penicillin G"/>
                          </playingEntity></participantRole></participant>
                          <entryRelationship typeCode="MFST">
                            <observation classCode="OBS" moodCode="EVN">
                              <value xsi:type="CD" code="247472004" codeSystem="2.16.840.1.113883.6.96" displayName="Hives"/>
                              <entryRelationship typeCode="SUBJ">
                                <observation classCode="OBS" moodCode="EVN">
                                  <code code="SEV" codeSystem="2.16.840.1.113883.5.4"/>
                                  <value xsi:type="CD" code="6736007" codeSystem="2.16.840.1.113883.6.96" displayName="Moderate"/>
                                </observation>
                              </entryRelationship>
                            </observation>
                          </entryRelationship>
                        </observation>
                      </entry>
                    </section></component>
                    <component><section>
                      <code code="10160-0" codeSystem="2.16.840.1.113883.6.1" displayName="Medications"/>
                      <title>Medications</title>
                      <text><content ID="m1">Amlodipine 5mg daily</content></text>
                      <entry>
                        <substanceAdministration classCode="SBADM" moodCode="EVN">
                          <id root="2.16.840.1.113883.19.5.1" extension="med-1"/>
                          <text><reference value="#m1"/></text>
                          <statusCode code="active"/>
                          <effectiveTime><low value="20230101"/></effectiveTime>
                          <routeCode code="C38288" codeSystem="2.16.840.1.113883.3.26.1.1" displayName="ORAL"/>
                          <doseQuantity value="5" unit="mg"/>
                          <consumable><manufacturedProduct><manufacturedMaterial>
                            <code code="197361" codeSystem="2.16.840.1.113883.6.88" displayName="Amlodipine 5 MG Oral Tablet"/>
                          </manufacturedMaterial></manufacturedProduct></consumable>
                        </substanceAdministration>
                      </entry>
                    </section></component>
                    <component><section>
                      <code code="46240-8" codeSystem="2.16.840.1.113883.6.1" displayName="Encounters"/>
                      <title>Encounters</title>
                      <text><content ID="e1">Office visit</content></text>
                      <entry>
                        <encounter classCode="ENC" moodCode="EVN">
                          <id root="2.16.840.1.113883.19.5.1" extension="enc-1"/>
                          <code code="99213" codeSystem="2.16.840.1.113883.6.12" displayName="Outpatient visit"/>
                          <text><reference value="#e1"/></text>
                          <statusCode code="completed"/>
                          <effectiveTime value="20250110"/>
                        </encounter>
                      </entry>
                    </section></component>
                    <component><section>
                      <code code="10157-6" codeSystem="2.16.840.1.113883.6.1" displayName="Family history"/>
                      <title>Family History</title>
                      <text><paragraph>Father: MI; no diabetes</paragraph></text>
                      <entry>
                        <organizer classCode="BATTERY" moodCode="EVN">
                          <id root="2.16.840.1.113883.19.5.1" extension="fam-1"/>
                          <statusCode code="completed"/>
                          <subject><relatedSubject classCode="PRS">
                            <code code="FTH" codeSystem="2.16.840.1.113883.5.111" displayName="Father"/>
                          </relatedSubject></subject>
                          <component><observation classCode="OBS" moodCode="EVN">
                            <value xsi:type="CD" code="22298006" codeSystem="2.16.840.1.113883.6.96" displayName="Myocardial infarction"/>
                          </observation></component>
                          <component><observation classCode="OBS" moodCode="EVN" negationInd="true">
                            <value xsi:type="CD" code="73211009" codeSystem="2.16.840.1.113883.6.96" displayName="Diabetes mellitus"/>
                          </observation></component>
                        </organizer>
                      </entry>
                    </section></component>
                    <component><section>
                      <code code="18776-5" codeSystem="2.16.840.1.113883.6.1" displayName="Plan of care"/>
                      <title>Plan of Treatment</title>
                      <text><paragraph>Follow-up</paragraph></text>
                      <entry>
                        <observation classCode="OBS" moodCode="INT" negationInd="true">
                          <id root="2.16.840.1.113883.19.5.1" extension="cp-1"/>
                          <code code="183652008" codeSystem="2.16.840.1.113883.6.96" displayName="Follow-up visit"/>
                          <effectiveTime value="20261220"/>
                        </observation>
                      </entry>
                    </section></component>
                    <component><section>
                      <code code="42348-3" codeSystem="2.16.840.1.113883.6.1" displayName="Advance directives"/>
                      <title>Advance Directives</title>
                      <text><paragraph>No advance directives</paragraph></text>
                    </section></component>
                  </structuredBody></component>
                </ClinicalDocument>
                """;

        var extractor = new CdaClinicalExtractor();
        CcdExtract ccd = extractor.extract(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        CdaToFhirMapper.MappingResult result = CdaToFhirMapper.map("synthetic-ccd.xml", ccd);

        assertValidFhirR4(result.bundleJson());

        JsonNode bundle = JSON.readTree(result.bundleJson());
        JsonNode cond = findByType(bundle, "Condition");
        assertEquals("resolved", cond.get("clinicalStatus").get("coding").get(0).get("code").asText());
        assertEquals("2020-01-01", cond.get("onsetDateTime").asText());
        assertEquals("2024-06-01", cond.get("abatementDateTime").asText());

        JsonNode allergy = findByType(bundle, "AllergyIntolerance");
        assertEquals("allergy", allergy.get("type").asText());
        assertEquals("medication", allergy.get("category").get(0).asText());
        assertEquals("moderate", allergy.get("reaction").get(0).get("severity").asText());

        JsonNode med = findByType(bundle, "MedicationStatement");
        assertEquals("active", med.get("status").asText());
        assertEquals(5, med.get("dosage").get(0).get("doseAndRate").get(0).get("doseQuantity").get("value").asInt());
        assertEquals("med-1", med.get("identifier").get(0).get("value").asText());

        // Source ID preserved on Encounter, FamilyMemberHistory, CarePlan; negated Family obs omitted; negated CarePlan cancelled.
        JsonNode enc = findByType(bundle, "Encounter");
        assertEquals("enc-1", enc.get("identifier").get(0).get("value").asText());

        JsonNode fam = findByType(bundle, "FamilyMemberHistory");
        assertEquals("fam-1", fam.get("identifier").get(0).get("value").asText());
        assertEquals(1, fam.get("condition").size());
        assertEquals("22298006", fam.get("condition").get(0).get("code").get("coding").get(0).get("code").asText());

        JsonNode cp = findByType(bundle, "CarePlan");
        assertEquals("cp-1", cp.get("identifier").get(0).get("value").asText());
        assertEquals("cancelled", cp.get("activity").get(0).get("detail").get("status").asText());

        // Null-flavored problem, negated family obs, Encounter.class default, CarePlan effectiveTime, Advance Directives, custodian in loss report.
        assertTrue(result.lossReport().unmapped().stream().anyMatch(u -> u.reason().contains("nullFlavor")));
        assertTrue(result.lossReport().unmapped().stream().anyMatch(u -> u.reason().contains("Negated family history")));
        assertTrue(result.lossReport().unmapped().stream().anyMatch(u -> u.cdaElement().equals("Encounter.class")));
        assertTrue(result.lossReport().unmapped().stream().anyMatch(u -> u.cdaElement().equals("effectiveTime")));
        assertTrue(result.lossReport().unmapped().stream().anyMatch(u -> u.cdaElement().contains("Advance Directives")));
        assertTrue(result.lossReport().unmapped().stream().anyMatch(u -> u.cdaElement().equals("Header/custodian")));
        assertTrue(result.lossReport().toMarkdown().contains("This conversion is **lossy**"));
        assertTrue(result.lossReport().toHtml().contains("Lossy conversion notice"));
    }

    @Test
    void cliMapSubcommandWritesBundleAndLossReportsAndHandlesErrors(@TempDir Path tempDir) throws Exception {
        Path bundleOut = tempDir.resolve("bundle.json");
        Path lossJson = tempDir.resolve("loss.json");
        Path lossMd = tempDir.resolve("loss.md");
        Path lossHtml = tempDir.resolve("loss.html");

        var outBytes = new ByteArrayOutputStream();
        var errBytes = new ByteArrayOutputStream();
        int code = Cli.run(new String[] {
                "map", "samples/corpus/hl7-ccda-r21-ccd.xml",
                "--out", bundleOut.toString(),
                "--loss-report", lossJson.toString(),
                "--loss-markdown", lossMd.toString(),
                "--loss-html", lossHtml.toString()
        }, new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));

        assertEquals(Cli.EXIT_CLEAN, code, errBytes.toString(StandardCharsets.UTF_8));
        assertTrue(Files.isRegularFile(bundleOut));
        assertTrue(Files.isRegularFile(lossJson));
        assertTrue(Files.isRegularFile(lossMd));
        assertTrue(Files.isRegularFile(lossHtml));
        assertTrue(Files.readString(lossHtml).contains("CDA to FHIR R4 Mapping Loss Report"));
        assertValidFhirR4(Files.readString(bundleOut));
        assertSemanticBundleContents(JSON.readTree(Files.readString(bundleOut)),
                "urn:oid:2.16.840.1.113883.4.1", "444222222");

        // Also validate packaged CLI map output for Care Plan and ELGA with HAPI FHIR R4.
        for (String[] spec : new String[][] {
                {"samples/corpus/hl7-ccda-r21-care-plan.xml", "cp-bundle.json", "cp-loss.json",
                        "urn:oid:2.16.840.1.113883.4.1", "444222222"},
                {"samples/synthetic/elga-eimpfpass-synthetic.xml", "elga-bundle.json", "elga-loss.json",
                        "urn:oid:1.2.40.0.10.1.4.3.1", "0000010180"}
        }) {
            Path bOut = tempDir.resolve(spec[1]);
            Path lOut = tempDir.resolve(spec[2]);
            int rc = Cli.run(new String[] {"map", spec[0], "--out", bOut.toString(), "--loss-report", lOut.toString()},
                    new PrintStream(new ByteArrayOutputStream()), new PrintStream(new ByteArrayOutputStream()));
            assertEquals(Cli.EXIT_CLEAN, rc, spec[0]);
            String rawBundle = Files.readString(bOut);
            assertValidFhirR4(rawBundle);
            assertSemanticBundleContents(JSON.readTree(rawBundle), spec[3], spec[4]);
        }

        // Missing --out exits 2.
        assertEquals(Cli.EXIT_USAGE_OR_IO, Cli.run(
                new String[] {"map", "samples/corpus/hl7-ccda-r21-ccd.xml"},
                new PrintStream(new ByteArrayOutputStream()), new PrintStream(new ByteArrayOutputStream())));

        // XXE payload exits 1.
        Path xxe = tempDir.resolve("xxe.xml");
        Files.writeString(xxe, "<!DOCTYPE x [<!ENTITY a 'b'>]><ClinicalDocument xmlns='urn:hl7-org:v3'/>",
                StandardCharsets.UTF_8);
        assertEquals(Cli.EXIT_FINDINGS, Cli.run(
                new String[] {"map", xxe.toString(), "--out", tempDir.resolve("out.json").toString()},
                new PrintStream(new ByteArrayOutputStream()), new PrintStream(new ByteArrayOutputStream())));
    }

    @Test
    void extractorRejectsXxeAndOversizedStreams() {
        var extractor = new CdaClinicalExtractor(128);
        String xxe = "<!DOCTYPE foo [<!ENTITY a 'b'>]><ClinicalDocument xmlns='urn:hl7-org:v3'/>";
        assertThrows(CdaParseException.class,
                () -> extractor.extract(new ByteArrayInputStream(xxe.getBytes(StandardCharsets.UTF_8))));

        String big = "<ClinicalDocument xmlns='urn:hl7-org:v3'>" + " ".repeat(256) + "</ClinicalDocument>";
        assertThrows(CdaParseException.class,
                () -> extractor.extract(new ByteArrayInputStream(big.getBytes(StandardCharsets.UTF_8))));
    }

    private static void assertValidFhirR4(String bundleJson) {
        ValidationResult result = fhirValidator.validateWithResult(bundleJson);
        List<SingleValidationMessage> errors = result.getMessages().stream()
                .filter(m -> m.getSeverity().ordinal() >= ResultSeverityEnum.ERROR.ordinal())
                .toList();
        assertEquals(List.of(), errors, "HAPI FHIR R4 validation errors:\n" + errors);
    }

    @Test
    void mapsNegatedCarePlanActivitiesAndRejectsCorruptedBundleSemantics() throws Exception {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <ClinicalDocument xmlns="urn:hl7-org:v3" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
                  <id root="2.16.840.1.113883.19.5.1" extension="cp-neg-1"/>
                  <code code="18776-5" codeSystem="2.16.840.1.113883.6.1" displayName="Plan of care note"/>
                  <recordTarget><patientRole>
                    <id root="2.16.840.1.113883.19.5.1" extension="pat-neg"/>
                    <patient><name><given>Ada</given><family>Lovelace</family></name></patient>
                  </patientRole></recordTarget>
                  <component><structuredBody><component><section>
                    <code code="18776-5" codeSystem="2.16.840.1.113883.6.1" displayName="Plan of Treatment"/>
                    <title>Plan of Treatment</title>
                    <entry><act classCode="ACT" moodCode="EVN" negationInd="true">
                      <id root="2.16.840.1.113883.19.5.1" extension="act-neg"/>
                      <code code="362956003" codeSystem="2.16.840.1.113883.6.96" displayName="Intervention"/>
                      <statusCode code="completed"/>
                    </act></entry>
                    <entry><act classCode="ACT" moodCode="EVN">
                      <id root="2.16.840.1.113883.19.5.1" extension="act-done"/>
                      <code code="423171007" codeSystem="2.16.840.1.113883.6.96" displayName="Elevation of head of bed"/>
                      <statusCode code="completed"/>
                    </act></entry>
                  </section></component></structuredBody></component>
                </ClinicalDocument>
                """;
        var extractor = new CdaClinicalExtractor();
        CcdExtract ccd = extractor.extract(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        String bundleJson = CdaToFhirMapper.map("negated-careplan.xml", ccd).bundleJson();
        assertValidFhirR4(bundleJson);

        JsonNode bundle = JSON.readTree(bundleJson);
        assertSemanticBundleContents(bundle, "urn:oid:2.16.840.1.113883.19.5.1", "pat-neg");
        JsonNode cp = findByType(bundle, "CarePlan");
        assertEquals("cancelled", cp.get("activity").get(0).get("detail").get("status").asText());
        assertEquals("completed", cp.get("activity").get(1).get("detail").get("status").asText());

        // Deliberately wrong Patient identifier must fail semantic assertions.
        assertThrows(AssertionError.class,
                () -> assertSemanticBundleContents(bundle, "urn:oid:2.16.840.1.113883.19.5.1", "wrong-id"));

        // Deliberately broken Patient reference on CarePlan must fail semantic assertions.
        var brokenNode = (com.fasterxml.jackson.databind.node.ObjectNode) cp.deepCopy();
        brokenNode.putObject("subject").put("reference", "urn:uuid:00000000-0000-0000-0000-000000000000");
        var mutatedBundle = (com.fasterxml.jackson.databind.node.ObjectNode) bundle.deepCopy();
        for (int i = 0; i < mutatedBundle.get("entry").size(); i++) {
            if ("CarePlan".equals(mutatedBundle.get("entry").get(i).get("resource").get("resourceType").asText())) {
                ((com.fasterxml.jackson.databind.node.ObjectNode) mutatedBundle.get("entry").get(i))
                        .set("resource", brokenNode);
            }
        }
        assertThrows(AssertionError.class,
                () -> assertSemanticBundleContents(mutatedBundle, "urn:oid:2.16.840.1.113883.19.5.1", "pat-neg"));
    }

    private static final java.util.Map<String, String> EXPECTED_PATIENT_REF_FIELD = java.util.Map.of(
            "Condition", "subject",
            "Observation", "subject",
            "Procedure", "subject",
            "Encounter", "subject",
            "CarePlan", "subject",
            "Goal", "subject",
            "MedicationStatement", "subject",
            "AllergyIntolerance", "patient",
            "Immunization", "patient",
            "FamilyMemberHistory", "patient");

    private static void assertSemanticBundleContents(
            JsonNode bundle, String expectedPatientSystem, String expectedPatientValue) {
        String patientFullUrl = null;
        for (JsonNode entry : bundle.get("entry")) {
            if ("Patient".equals(entry.get("resource").get("resourceType").asText())) {
                patientFullUrl = entry.get("fullUrl").asText();
                JsonNode ids = entry.get("resource").get("identifier");
                assertTrue(ids != null && ids.isArray() && !ids.isEmpty(), "Patient must carry identifiers");
                boolean matched = false;
                for (JsonNode id : ids) {
                    if (expectedPatientSystem.equals(id.path("system").asText())
                            && expectedPatientValue.equals(id.path("value").asText())) {
                        matched = true;
                    }
                }
                assertTrue(matched, "Patient identifier mismatch; expected "
                        + expectedPatientSystem + "|" + expectedPatientValue);
                break;
            }
        }
        assertTrue(patientFullUrl != null && !patientFullUrl.isBlank(), "Bundle must contain Patient fullUrl");

        int clinicalWithIdentifier = 0;
        int obsWithValue = 0;
        for (JsonNode entry : bundle.get("entry")) {
            JsonNode res = entry.get("resource");
            String type = res.get("resourceType").asText();
            if ("Patient".equals(type) || "Provenance".equals(type)) {
                continue;
            }
            String refField = EXPECTED_PATIENT_REF_FIELD.get(type);
            assertTrue(refField != null, "Unexpected clinical resourceType without reference expectation: " + type);
            if (res.has("identifier") && res.get("identifier").isArray() && !res.get("identifier").isEmpty()) {
                clinicalWithIdentifier++;
            }
            assertEquals(patientFullUrl, res.get(refField).get("reference").asText(),
                    type + "." + refField + ".reference must target Patient");

            switch (type) {
                case "Observation" -> {
                    assertTrue(res.has("code") && (res.get("code").has("coding") || res.get("code").has("text")),
                            "Observation requires code");
                    if (res.has("valueQuantity") || res.has("valueCodeableConcept") || res.has("valueString")) {
                        obsWithValue++;
                    }
                }
                case "Encounter" -> assertTrue(res.has("class") && res.get("class").has("code"),
                        "Encounter requires class.code");
                case "CarePlan" -> {
                    assertTrue(res.has("status") && !res.get("status").asText().isBlank(), "CarePlan requires status");
                    JsonNode acts = res.get("activity");
                    assertTrue(acts != null && acts.isArray() && !acts.isEmpty(), "CarePlan requires activities");
                    for (JsonNode act : acts) {
                        JsonNode detail = act.get("detail");
                        assertTrue(detail != null && detail.has("status") && detail.has("code"),
                                "CarePlan.activity.detail requires code and status");
                    }
                }
                default -> {
                }
            }
        }
        if (clinicalWithIdentifier == 0) {
            assertTrue(bundle.toString().contains("\"Immunization\""),
                    "Clinical resources must preserve CDA source identifiers");
        }
        if (bundle.toString().contains("\"Observation\"")) {
            assertTrue(obsWithValue >= 1, "At least one Observation must carry a mapped value");
        }
    }

    private static void assertHasObservation(JsonNode bundle, String code, double expectedVal, String expectedUnit) {
        for (JsonNode entry : bundle.get("entry")) {
            JsonNode res = entry.get("resource");
            if (!"Observation".equals(res.get("resourceType").asText())) {
                continue;
            }
            for (JsonNode coding : res.path("code").path("coding")) {
                if (code.equals(coding.path("code").asText())) {
                    assertEquals(expectedVal, res.path("valueQuantity").path("value").asDouble(), 0.001,
                            "Observation " + code + " value mismatch");
                    assertEquals(expectedUnit, res.path("valueQuantity").path("unit").asText(),
                            "Observation " + code + " unit mismatch");
                    return;
                }
            }
        }
        throw new AssertionError("Expected Observation with code " + code + " not found");
    }

    private static JsonNode findByType(JsonNode bundle, String resourceType) {
        for (JsonNode entry : bundle.get("entry")) {
            JsonNode resource = entry.get("resource");
            if (resourceType.equals(resource.get("resourceType").asText())) {
                return resource;
            }
        }
        throw new AssertionError("No resource of type " + resourceType + " found in Bundle");
    }
}
