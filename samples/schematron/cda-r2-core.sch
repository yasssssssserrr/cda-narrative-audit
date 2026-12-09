<?xml version="1.0" encoding="UTF-8"?>
<schema xmlns="http://purl.oclc.org/dsdl/schematron">
  <title>Core HL7 CDA R2 Header and Section Constraints (MIT)</title>
  <ns prefix="cda" uri="urn:hl7-org:v3"/>
  <pattern id="cda-header">
    <rule context="/cda:ClinicalDocument">
      <assert id="CORE-01" role="error" test="cda:id[@root or @nullFlavor]">ClinicalDocument SHALL contain at least one id.</assert>
      <assert id="CORE-02" role="error" test="cda:code[@code or @nullFlavor]">ClinicalDocument SHALL contain a document type code.</assert>
      <assert id="CORE-03" role="error" test="cda:effectiveTime[@value or @nullFlavor]">ClinicalDocument SHALL contain effectiveTime.</assert>
      <assert id="CORE-04" role="error" test="cda:confidentialityCode[@code or @nullFlavor]">ClinicalDocument SHALL contain confidentialityCode.</assert>
      <assert id="CORE-05" role="error" test="cda:recordTarget/cda:patientRole">ClinicalDocument SHALL contain recordTarget/patientRole.</assert>
    </rule>
    <rule context="//cda:section">
      <assert id="CORE-06" role="warning" test="cda:title">Section SHOULD contain a human-readable title.</assert>
    </rule>
  </pattern>
</schema>
