package org.mono2micro.parser.representation;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.source.SourceSpan;

/** Required v2 extension for exact annotation member/value occurrence semantics. */
public record JavaAnnotationOccurrenceExtension(
        String schemaVersion, String profileId, String baseAnalysisId, String sourceFileId,
        List<ApplicationValueFact> applicationValues,
        List<DefaultValueFact> defaultValues,
        List<OccurrenceTerminalFact> occurrenceTerminals,
        AssuranceSummary assurance,
        List<String> requirementRefs,
        List<AnnotationRepresentationCoverage.Candidate> representationCoverage) {
    public static final String SCHEMA_VERSION = "java-annotation-occurrence-extension-v1";
    public static final String NAMESPACE = "org.mono2micro.java.annotationoccurrences";
    public static final String PROFILE_ID = JavaStaticSemanticsExtension.PROFILE_ID;

    public JavaAnnotationOccurrenceExtension(String schemaVersion, String profileId, String baseAnalysisId,
            String sourceFileId, List<ApplicationValueFact> applications, List<DefaultValueFact> defaults,
            List<OccurrenceTerminalFact> terminals, AssuranceSummary assurance, List<String> requirements) {
        this(schemaVersion, profileId, baseAnalysisId, sourceFileId, applications, defaults,
                terminals, assurance, requirements, null);
    }

    public JavaAnnotationOccurrenceExtension {
        require(schemaVersion, "schemaVersion"); require(profileId, "profileId");
        require(baseAnalysisId, "baseAnalysisId"); require(sourceFileId, "sourceFileId");
        if (!SCHEMA_VERSION.equals(schemaVersion) || !PROFILE_ID.equals(profileId) || assurance == null)
            throw new IllegalArgumentException("Invalid annotation occurrence extension identity");
        representationCoverage = representationCoverage == null ? null : representationCoverage.stream().sorted().toList();
        applicationValues = applicationValues.stream().sorted().toList();
        defaultValues = defaultValues.stream().sorted().toList();
        occurrenceTerminals = occurrenceTerminals.stream().sorted().toList();
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
        HashSet<String> ids = new HashSet<>();
        java.util.stream.Stream.concat(applicationValues.stream().map(ApplicationValueFact::id),
                defaultValues.stream().map(DefaultValueFact::id)).forEach(value -> {
            if (!ids.add(value)) throw new IllegalArgumentException(
                    "Duplicate annotation occurrence fact ID: " + value);
        });
    }

    public Map<String, Object> toPayload() {
        TreeMap<String, Object> result = new TreeMap<>();
        if (representationCoverage != null) {
            result.put("representation_contract", AnnotationRepresentationCoverage.CONTRACT);
            result.put("representation_coverage", representationCoverage);
        }
        result.put("application_values", applicationValues);
        result.put("assurance", assurance);
        result.put("base_analysis_id", baseAnalysisId);
        result.put("default_values", defaultValues);
        result.put("occurrence_terminals", occurrenceTerminals);
        result.put("profile_id", profileId);
        result.put("requirement_refs", requirementRefs);
        result.put("schema_version", schemaVersion);
        result.put("source_file_id", sourceFileId);
        return Map.copyOf(result);
    }

    public record ApplicationValueFact(
            String id, String semanticKey, String annotationTargetFactId, String targetId,
            String targetKind, String annotationType,
            ResolutionResult<SymbolReference> typeResolution, SourceSpan span,
            String exactSourceSlice, List<AnnotationValueRecord> memberValues,
            List<String> requirementRefs) implements Comparable<ApplicationValueFact> {
        public ApplicationValueFact {
            require(id, "id"); require(semanticKey, "semanticKey");
            require(annotationTargetFactId, "annotationTargetFactId"); require(targetId, "targetId");
            require(targetKind, "targetKind"); require(annotationType, "annotationType");
            if (typeResolution == null || span == null || exactSourceSlice == null)
                throw new IllegalArgumentException("Annotation application evidence is incomplete");
            memberValues = List.copyOf(memberValues);
            requirementRefs = requirementRefs.stream().distinct().sorted().toList();
        }
        @Override public int compareTo(ApplicationValueFact other) { return id.compareTo(other.id); }
    }

    public record DefaultValueFact(
            String id, String semanticKey, String declarationId, String memberName,
            SourceSpan memberNameSpan, String exactMemberName, SourceSpan valueSpan,
            String exactValueSlice, SourceSpan declarationSpan, String exactDeclarationSlice,
            AnnotationValueRecord value, List<String> requirementRefs)
            implements Comparable<DefaultValueFact> {
        public DefaultValueFact {
            require(id, "id"); require(semanticKey, "semanticKey"); require(declarationId, "declarationId");
            require(memberName, "memberName"); require(exactMemberName, "exactMemberName");
            require(exactValueSlice, "exactValueSlice"); require(exactDeclarationSlice, "exactDeclarationSlice");
            if (memberNameSpan == null || valueSpan == null || declarationSpan == null || value == null)
                throw new IllegalArgumentException("Annotation default evidence is incomplete");
            requirementRefs = requirementRefs.stream().distinct().sorted().toList();
        }
        @Override public int compareTo(DefaultValueFact other) { return id.compareTo(other.id); }
    }

    public record OccurrenceTerminalFact(
            String family, String exactKind, String targetId, String ownerSuffix,
            SourceSpan span, String exactSourceSlice, String syntheticKind,
            String syntheticAnchor, String terminal) implements Comparable<OccurrenceTerminalFact> {
        public OccurrenceTerminalFact {
            require(family, "family"); require(exactKind, "exactKind"); require(targetId, "targetId");
            if (ownerSuffix == null || ((span == null) == (syntheticKind == null)))
                throw new IllegalArgumentException("Invalid annotation occurrence terminal");
            if (span == null) { require(syntheticKind, "syntheticKind"); require(syntheticAnchor, "syntheticAnchor"); }
            else if (exactSourceSlice == null || syntheticAnchor != null)
                throw new IllegalArgumentException("Source occurrence evidence is incomplete");
            if (!"EMITTED".equals(terminal))
                throw new IllegalArgumentException("Recovered annotation occurrence must be emitted");
        }
        @Override public int compareTo(OccurrenceTerminalFact other) {
            return key().compareTo(other.key());
        }
        private String key() {
            return family + '|' + exactKind + '|' + targetId + '|' + ownerSuffix + '|'
                    + (span == null ? syntheticKind + '|' + syntheticAnchor
                    : span.startUtf8Byte() + ":" + span.endUtf8Byte());
        }
    }

    public record AssuranceSummary(
            String contractVersion, long censusOccurrences, long terminalOccurrences,
            long missingOccurrences, long extraOccurrences, long duplicateTerminals,
            long spanMismatches, long ownerMismatches, long kindMismatches) {
        public AssuranceSummary {
            require(contractVersion, "contractVersion");
            long[] counts = {censusOccurrences, terminalOccurrences, missingOccurrences,
                    extraOccurrences, duplicateTerminals, spanMismatches, ownerMismatches, kindMismatches};
            for (long value : counts) if (value < 0)
                throw new IllegalArgumentException("Negative occurrence-assurance count");
            if (missingOccurrences != 0 || extraOccurrences != 0 || duplicateTerminals != 0
                    || spanMismatches != 0 || ownerMismatches != 0 || kindMismatches != 0
                    || censusOccurrences != terminalOccurrences)
                throw new IllegalArgumentException("Scientific occurrence assurance does not close");
        }
    }

    private static void require(String value, String label) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(label + " is required");
    }
}
