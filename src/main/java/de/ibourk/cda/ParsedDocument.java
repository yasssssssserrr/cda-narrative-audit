package de.ibourk.cda;

import java.util.List;

/**
 * Pure domain snapshot of the narrative-relevant elements extracted from one HL7 CDA document.
 * Contains no XML, IO, or CLI types so the rule engine stays independent of parsing and IO.
 */
public record ParsedDocument(
        String documentId,
        List<IdDefinition> idDefinitions,
        List<EntryReference> entryReferences,
        List<CodedElement> codedElements,
        List<EntryStatement> entryStatements,
        List<SectionInfo> sections) {

    /** An XML element carrying an {@code ID} attribute. */
    public record IdDefinition(String id, boolean inNarrative, String xpath, int line) {
    }

    /** A {@code reference} element inside an entry's {@code text} or {@code originalText}. */
    public record EntryReference(String rawValue, boolean hasValueAttribute, String xpath, int line) {
    }

    /** A coded CDA element with {@code @code} and {@code @codeSystem} or {@code @codeSystemName}. */
    public record CodedElement(
            String elementName,
            String code,
            String codeSystem,
            String displayName,
            boolean hasNullFlavor,
            String xpath,
            int line) {
    }

    /** A leaf clinical statement inside an {@code entry} that carries a code. */
    public record EntryStatement(
            String elementName,
            boolean hasCodedElement,
            boolean hasNarrativeReference,
            boolean hasNullFlavor,
            String xpath,
            int line) {
    }

    /** A CDA {@code section} element with its narrative presence and direct entry count. */
    public record SectionInfo(
            boolean hasTextElement,
            boolean hasNonEmptyNarrative,
            int directEntryCount,
            String xpath,
            int line) {
    }
}
