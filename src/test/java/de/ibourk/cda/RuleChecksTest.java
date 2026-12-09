package de.ibourk.cda;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * Tests each audit rule (CDA-N001 through CDA-N008) with both a minimal triggering CDA
 * and a minimal clean CDA, plus scoring and CDA edge cases.
 */
class RuleChecksTest {

    private final CdaXmlParser parser = new CdaXmlParser();

    private DocumentReport auditXml(String xml) throws CdaParseException {
        ParsedDocument doc = parser.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        return CdaAuditor.audit("synthetic.xml", doc);
    }

    private static String wrapSection(String sectionBody) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <ClinicalDocument xmlns="urn:hl7-org:v3" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
                  <id root="2.16.840.1.113883.19.5" extension="doc-1"/>
                  <component>
                    <structuredBody>
                      <component>
                        <section>
                %s
                        </section>
                      </component>
                    </structuredBody>
                  </component>
                </ClinicalDocument>
                """.formatted(sectionBody);
    }

    @Test
    void n001_brokenNarrativeReference_triggersAndPasses() throws Exception {
        DocumentReport bad = auditXml(wrapSection("""
                          <text><content ID="p1">Asthma</content></text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma">
                                <originalText><reference value="#does-not-exist"/></originalText>
                              </code>
                            </observation>
                          </entry>
                """));
        assertEquals(1L, bad.countsByRule().get("CDA-N001"));
        assertEquals(Severity.ERROR, bad.findings().stream()
                .filter(f -> f.rule() == Rule.CDA_N001).findFirst().orElseThrow().severity());

        DocumentReport emptyFragment = auditXml(wrapSection("""
                          <text><content ID="p1">Asthma</content></text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <text><reference value="#"/></text>
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                            </observation>
                          </entry>
                """));
        assertEquals(1L, emptyFragment.countsByRule().get("CDA-N001"));

        DocumentReport good = auditXml(wrapSection("""
                          <text><content ID="p1">Asthma</content></text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma">
                                <originalText><reference value="#p1"/></originalText>
                              </code>
                            </observation>
                          </entry>
                """));
        assertEquals(0, good.findings().size());
        assertEquals(100, good.score());
    }

    @Test
    void n002_referenceWithoutHash_triggersAndPasses() throws Exception {
        DocumentReport missingHash = auditXml(wrapSection("""
                          <text><content ID="p1">Asthma</content></text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <text><reference value="p1"/></text>
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                            </observation>
                          </entry>
                """));
        assertEquals(1L, missingHash.countsByRule().get("CDA-N002"));
        assertEquals(95, missingHash.score());

        DocumentReport missingAttr = auditXml(wrapSection("""
                          <text><content ID="p1">Asthma</content></text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <text><reference/></text>
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                            </observation>
                          </entry>
                """));
        assertEquals(1L, missingAttr.countsByRule().get("CDA-N002"));

        DocumentReport good = auditXml(wrapSection("""
                          <text><content ID="p1">Asthma</content></text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <text><reference value="#p1"/></text>
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                            </observation>
                          </entry>
                """));
        assertTrue(!good.countsByRule().containsKey("CDA-N002"));
    }

    @Test
    void n003_referenceOutsideNarrative_triggersAndPasses() throws Exception {
        DocumentReport bad = auditXml(wrapSection("""
                          <text><paragraph>See image</paragraph></text>
                          <entry>
                            <observationMedia ID="img1" classCode="OBS" moodCode="EVN">
                              <value mediaType="image/png">AA==</value>
                            </observationMedia>
                          </entry>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <text><reference value="#img1"/></text>
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                            </observation>
                          </entry>
                """));
        assertEquals(1L, bad.countsByRule().get("CDA-N003"));
        assertTrue(!bad.countsByRule().containsKey("CDA-N001"));
        assertEquals(85, bad.score());

        DocumentReport good = auditXml(wrapSection("""
                          <text><content ID="p1">Asthma</content></text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <text><reference value="#p1"/></text>
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                            </observation>
                          </entry>
                """));
        assertTrue(!good.countsByRule().containsKey("CDA-N003"));
    }

    @Test
    void n004_duplicateId_triggersAndPasses() throws Exception {
        DocumentReport bad = auditXml(wrapSection("""
                          <text>
                            <content ID="dup1">First</content>
                            <content ID="dup1">Second</content>
                          </text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <text><reference value="#dup1"/></text>
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                            </observation>
                          </entry>
                """));
        assertEquals(1L, bad.countsByRule().get("CDA-N004"));
        assertEquals(85, bad.score());

        DocumentReport good = auditXml(wrapSection("""
                          <text>
                            <content ID="id1">First</content>
                            <content ID="id2">Second</content>
                          </text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <text><reference value="#id1"/></text>
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma">
                                <originalText><reference value="#id2"/></originalText>
                              </code>
                            </observation>
                          </entry>
                """));
        assertTrue(!good.countsByRule().containsKey("CDA-N004"));
    }

    @Test
    void n005_unreferencedNarrativeId_triggersAsInfoAndDoesNotPenalizeScore() throws Exception {
        DocumentReport withUnref = auditXml(wrapSection("""
                          <text>
                            <content ID="p1">Asthma</content>
                            <content ID="extra">Footnote text</content>
                          </text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <text><reference value="#p1"/></text>
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                            </observation>
                          </entry>
                """));
        assertEquals(1L, withUnref.countsByRule().get("CDA-N005"));
        assertEquals(1L, withUnref.infoCount());
        assertEquals(100, withUnref.score());

        DocumentReport allReferenced = auditXml(wrapSection("""
                          <text><content ID="p1">Asthma</content></text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <text><reference value="#p1"/></text>
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                            </observation>
                          </entry>
                """));
        assertTrue(!allReferenced.countsByRule().containsKey("CDA-N005"));
    }

    @Test
    void n006_codedEntryWithoutNarrativeReference_triggersAsInfoAndSkipsWrapperAct() throws Exception {
        DocumentReport unlinked = auditXml(wrapSection("""
                          <text><paragraph>Asthma</paragraph></text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                            </observation>
                          </entry>
                """));
        assertEquals(1L, unlinked.countsByRule().get("CDA-N006"));
        assertEquals(100, unlinked.score());

        // Problem Concern Act wrapper with linked inner Observation should not trigger CDA-N006.
        DocumentReport concernWrapper = auditXml(wrapSection("""
                          <text><content ID="p1">Asthma</content></text>
                          <entry>
                            <act classCode="ACT" moodCode="EVN">
                              <code code="CONC" codeSystem="2.16.840.1.113883.5.6" displayName="Concern"/>
                              <entryRelationship typeCode="SUBJ">
                                <observation classCode="OBS" moodCode="EVN">
                                  <text><reference value="#p1"/></text>
                                  <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                                </observation>
                              </entryRelationship>
                            </act>
                          </entry>
                """));
        assertTrue(!concernWrapper.countsByRule().containsKey("CDA-N006"));
        assertEquals(0, concernWrapper.findings().size());
    }

    @Test
    void n007_missingDisplayName_triggersWarningAndRespectsNullFlavorAndCs() throws Exception {
        DocumentReport missing = auditXml(wrapSection("""
                          <text><content ID="p1">Asthma</content></text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <text><reference value="#p1"/></text>
                              <statusCode code="completed"/>
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96"/>
                            </observation>
                          </entry>
                """));
        assertEquals(1L, missing.countsByRule().get("CDA-N007"));
        assertEquals(95, missing.score());

        DocumentReport withNullFlavorAndDisplay = auditXml(wrapSection("""
                          <text><content ID="p1">Asthma</content></text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <text><reference value="#p1"/></text>
                              <statusCode code="completed"/>
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                              <value xsi:type="CD" code="UNK" codeSystem="2.16.840.1.113883.5.1008" nullFlavor="UNK"/>
                            </observation>
                          </entry>
                """));
        assertTrue(!withNullFlavorAndDisplay.countsByRule().containsKey("CDA-N007"));
        assertEquals(100, withNullFlavorAndDisplay.score());
    }

    @Test
    void n008_sectionWithEntriesButEmptyOrMissingText_triggersAndPassesWithTextOrMedia() throws Exception {
        DocumentReport missingText = auditXml(wrapSection("""
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                            </observation>
                          </entry>
                """));
        assertEquals(1L, missingText.countsByRule().get("CDA-N008"));
        assertEquals(85, missingText.score());

        DocumentReport whitespaceText = auditXml(wrapSection("""
                          <text>   \n\t  </text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                            </observation>
                          </entry>
                """));
        assertEquals(1L, whitespaceText.countsByRule().get("CDA-N008"));

        // Narrative with renderMultiMedia counts as non-empty.
        DocumentReport mediaNarrative = auditXml(wrapSection("""
                          <text><renderMultiMedia referencedObject="img1"/></text>
                          <entry>
                            <observationMedia ID="img1" classCode="OBS" moodCode="EVN">
                              <value mediaType="image/png">AA==</value>
                            </observationMedia>
                          </entry>
                """));
        assertTrue(!mediaNarrative.countsByRule().containsKey("CDA-N008"));

        // Section with no entries and empty text does not trigger CDA-N008.
        DocumentReport noEntries = auditXml(wrapSection("<title>Empty</title>"));
        assertTrue(!noEntries.countsByRule().containsKey("CDA-N008"));
    }

    @Test
    void actRelationshipReferenceIsNotTreatedAsNarrativePointer() throws Exception {
        DocumentReport doc = auditXml(wrapSection("""
                          <text><content ID="p1">Asthma</content></text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <text><reference value="#p1"/></text>
                              <code code="195967001" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                              <reference typeCode="REFR">
                                <externalDocument>
                                  <id root="1.2.3"/>
                                  <text mediaType="application/pdf"><reference value="AdvanceDirective.pdf"/></text>
                                </externalDocument>
                              </reference>
                            </observation>
                          </entry>
                """));
        assertEquals(0, doc.findings().size());
        assertEquals(100, doc.score());
    }

    @Test
    void n009_narrativeCodeTextMismatch_triggersAndRespectsPluralsAndLanguage() throws Exception {
        DocumentReport mismatch = auditXml(wrapSection("""
                          <text><content ID="p1">Essential hypertension</content></text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <code code="55607006" codeSystem="2.16.840.1.113883.6.96" displayName="Problem"/>
                              <value xsi:type="CD" code="44054006" codeSystem="2.16.840.1.113883.6.96" displayName="Type 2 diabetes mellitus">
                                <originalText><reference value="#p1"/></originalText>
                              </value>
                            </observation>
                          </entry>
                """));
        assertEquals(1L, mismatch.countsByRule().get("CDA-N009"));
        assertEquals(95, mismatch.score());

        DocumentReport pluralMatch = auditXml(wrapSection("""
                          <text><content ID="a1">Eggs</content></text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <code code="102263004" codeSystem="2.16.840.1.113883.6.96" displayName="Egg">
                                <originalText><reference value="#a1"/></originalText>
                              </code>
                            </observation>
                          </entry>
                """));
        assertTrue(!pluralMatch.countsByRule().containsKey("CDA-N009"));

        // Non-English document (de-AT ELGA) skips English lexical overlap check.
        String germanXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <ClinicalDocument xmlns="urn:hl7-org:v3">
                  <id root="1.2.40.0.34.99"/>
                  <languageCode code="de-AT"/>
                  <component><structuredBody><component><section>
                    <text><content ID="i1">FSME-Impfung</content></text>
                    <entry>
                      <substanceAdministration classCode="SBADM" moodCode="EVN">
                        <consumable><manufacturedProduct><manufacturedMaterial>
                          <code code="J07BA01" codeSystem="2.16.840.1.113883.6.73" displayName="Encephalitis, tick borne">
                            <originalText><reference value="#i1"/></originalText>
                          </code>
                        </manufacturedMaterial></manufacturedProduct></consumable>
                      </substanceAdministration>
                    </entry>
                  </section></component></structuredBody></component>
                </ClinicalDocument>
                """;
        DocumentReport german = auditXml(germanXml);
        assertTrue(!german.countsByRule().containsKey("CDA-N009"));
    }

    @Test
    void t001_offlineCodeSyntaxAndCheckDigits_catchesBadCodesAndPassesValidOnes() throws Exception {
        assertTrue(CodeSyntax.check("11450-4", CodeSyntax.OID_LOINC).isEmpty());
        assertTrue(CodeSyntax.check("34133-9", CodeSyntax.OID_LOINC).isEmpty());
        assertTrue(CodeSyntax.check("LA33-6", CodeSyntax.OID_LOINC).isEmpty());
        assertTrue(CodeSyntax.check("11450-5", CodeSyntax.OID_LOINC).isPresent());
        assertTrue(CodeSyntax.check("NOT-LOINC", CodeSyntax.OID_LOINC).isPresent());

        assertTrue(CodeSyntax.check("195967001", CodeSyntax.OID_SNOMED).isEmpty());
        assertTrue(CodeSyntax.check("59621000", CodeSyntax.OID_SNOMED).isEmpty());
        assertTrue(CodeSyntax.check("195967002", CodeSyntax.OID_SNOMED).isPresent());
        assertTrue(CodeSyntax.check("29308", CodeSyntax.OID_SNOMED).isPresent());

        assertTrue(CodeSyntax.check("E11.9", CodeSyntax.OID_ICD10_CM).isEmpty());
        assertTrue(CodeSyntax.check("999.9", CodeSyntax.OID_ICD10_CM).isPresent());
        assertTrue(CodeSyntax.check("J07BA01", CodeSyntax.OID_ATC).isEmpty());
        assertTrue(CodeSyntax.check("BADATC", CodeSyntax.OID_ATC).isPresent());
        assertTrue(CodeSyntax.check("197361", CodeSyntax.OID_RXNORM).isEmpty());
        assertTrue(CodeSyntax.check("RX-BAD", CodeSyntax.OID_RXNORM).isPresent());
        assertTrue(CodeSyntax.check("88", CodeSyntax.OID_CVX).isEmpty());
        assertTrue(CodeSyntax.check("CVX99", CodeSyntax.OID_CVX).isPresent());

        DocumentReport badLoinc = auditXml(wrapSection("""
                          <code code="11450-5" codeSystem="2.16.840.1.113883.6.1" displayName="Problem list"/>
                          <text><content ID="p1">Asthma</content></text>
                          <entry>
                            <observation classCode="OBS" moodCode="EVN">
                              <text><reference value="#p1"/></text>
                              <code code="195967002" codeSystem="2.16.840.1.113883.6.96" displayName="Asthma"/>
                            </observation>
                          </entry>
                """));
        assertEquals(2L, badLoinc.countsByRule().get("CDA-T001"));
    }

    @Test
    void scoreFormulaClampsAtZero() {
        assertEquals(100, CdaAuditor.computeScore(0, 0));
        assertEquals(85, CdaAuditor.computeScore(1, 0));
        assertEquals(95, CdaAuditor.computeScore(0, 1));
        assertEquals(65, CdaAuditor.computeScore(2, 1));
        assertEquals(0, CdaAuditor.computeScore(7, 0));
        assertEquals(0, CdaAuditor.computeScore(0, 25));
    }
}
