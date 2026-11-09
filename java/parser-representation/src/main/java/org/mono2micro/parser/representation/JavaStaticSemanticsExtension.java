package org.mono2micro.parser.representation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.mono2micro.parser.contract.GeneratedSourceProvenanceManifest;
import org.mono2micro.parser.contract.GeneratedSourceProvenanceManifest.ProcessorArtifact;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.source.SourceSpan;

/** Typed payload for the result-neutral {@code java-static-semantics-extension-v1}. */
public record JavaStaticSemanticsExtension(
        String schemaVersion,
        String profileId,
        String baseAnalysisId,
        String sourceFileId,
        List<DeclarationFact> declarations,
        List<StructuralRelationFact> structuralRelations,
        List<AnnotationTargetFact> annotationTargets,
        List<InvocationDetailFact> invocationDetails,
        List<NativeCandidateEvidence> nativeCandidateUniverse,
        GeneratedSourceProvenanceFact generatedSourceProvenance,
        List<FamilyCoverage> coverageFamilies,
        List<String> requirementRefs) {

    public static final String SCHEMA_VERSION = "java-static-semantics-extension-v1";
    public static final String PROFILE_ID = "JAVA_TEN_SUBJECT_VALIDATED_PROFILE_V1";
    public static final Set<String> RESOLUTION_STATUSES = java.util.Arrays.stream(
            ResolutionStatus.values()).map(Enum::name).collect(
                    java.util.stream.Collectors.toUnmodifiableSet());

    public JavaStaticSemanticsExtension(
            String schemaVersion, String profileId, String baseAnalysisId, String sourceFileId,
            List<DeclarationFact> declarations, List<StructuralRelationFact> structuralRelations,
            List<AnnotationTargetFact> annotationTargets, List<InvocationDetailFact> invocationDetails,
            List<FamilyCoverage> coverageFamilies, List<String> requirementRefs) {
        this(schemaVersion, profileId, baseAnalysisId, sourceFileId, declarations,
                structuralRelations, annotationTargets, invocationDetails, nativeEvidence(
                        declarations, structuralRelations, annotationTargets, invocationDetails),
                GeneratedSourceProvenanceFact.from(
                        GeneratedSourceProvenanceManifest.none(), List.of()),
                coverageFamilies, requirementRefs);
    }

    public JavaStaticSemanticsExtension {
        if (!SCHEMA_VERSION.equals(schemaVersion) || !PROFILE_ID.equals(profileId)
                || blank(baseAnalysisId) || blank(sourceFileId))
            throw new IllegalArgumentException("Invalid Java static-semantics extension identity");
        declarations = declarations.stream().sorted().toList();
        structuralRelations = structuralRelations.stream().sorted().toList();
        annotationTargets = annotationTargets.stream().sorted().toList();
        invocationDetails = invocationDetails.stream().sorted().toList();
        nativeCandidateUniverse = nativeCandidateUniverse.stream().sorted().toList();
        if (new HashSet<>(nativeCandidateUniverse.stream().map(
                NativeCandidateEvidence::candidateSha256).toList()).size()
                != nativeCandidateUniverse.size())
            throw new IllegalArgumentException("Duplicate Java native candidate fingerprint");
        if (generatedSourceProvenance == null)
            throw new IllegalArgumentException("Generated-source provenance is required");
        coverageFamilies = coverageFamilies.stream().sorted().toList();
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
        Set<String> ids = new HashSet<>();
        java.util.stream.Stream.of(
                declarations.stream().map(DeclarationFact::id),
                structuralRelations.stream().map(StructuralRelationFact::id),
                annotationTargets.stream().map(AnnotationTargetFact::id),
                invocationDetails.stream().map(InvocationDetailFact::id))
                .flatMap(value -> value).forEach(id -> {
                    if (!ids.add(id)) throw new IllegalArgumentException("Duplicate Java extension fact ID: " + id);
                });
        if (coverageFamilies.stream().map(FamilyCoverage::family).distinct().count() != coverageFamilies.size())
            throw new IllegalArgumentException("Duplicate Java extension coverage family");
    }

    public Map<String, Object> toPayload() {
        TreeMap<String, Object> payload = new TreeMap<>();
        payload.put("annotation_targets", annotationTargets);
        payload.put("base_analysis_id", baseAnalysisId);
        payload.put("coverage_families", coverageFamilies);
        payload.put("declarations", declarations);
        payload.put("generated_source_provenance", generatedSourceProvenance);
        payload.put("invocation_details", invocationDetails);
        payload.put("native_candidate_universe", nativeCandidateUniverse);
        payload.put("profile_id", profileId);
        payload.put("requirement_refs", requirementRefs);
        payload.put("schema_version", schemaVersion);
        payload.put("source_file_id", sourceFileId);
        payload.put("structural_relations", structuralRelations);
        return Map.copyOf(payload);
    }

    public record DeclarationFact(
            String id, String semanticKey, String kind, String baseEntityId, String ownerId, String name,
            String declaredTypeSyntax, String returnTypeSyntax, String visibility, List<String> modifiers,
            SourceSpan declarationSpan, SourceSpan nameSpan, SourceSpan returnTypeSpan,
            String exactSourceSlice, String exactNameSlice, boolean implicit, int sourceOrderOrdinal,
            String lexicalRole, List<String> requirementRefs, String typeParameterErasure)
            implements Comparable<DeclarationFact> {
        public DeclarationFact(String id, String semanticKey, String kind, String baseEntityId,
                String ownerId, String name, String declaredTypeSyntax, String returnTypeSyntax,
                String visibility, List<String> modifiers, SourceSpan declarationSpan, SourceSpan nameSpan,
                SourceSpan returnTypeSpan, String exactSourceSlice, String exactNameSlice, boolean implicit,
                int sourceOrderOrdinal, String lexicalRole, List<String> requirementRefs) {
            this(id, semanticKey, kind, baseEntityId, ownerId, name, declaredTypeSyntax, returnTypeSyntax,
                    visibility, modifiers, declarationSpan, nameSpan, returnTypeSpan, exactSourceSlice,
                    exactNameSlice, implicit, sourceOrderOrdinal, lexicalRole, requirementRefs, null);
        }
        public DeclarationFact {
            if (typeParameterErasure != null && (!"TYPE_PARAMETER".equals(kind) || blank(typeParameterErasure)))
                throw new IllegalArgumentException("Invalid type-parameter erasure evidence");
            require(id, "id"); require(semanticKey, "semanticKey"); require(kind, "kind");
            require(name, "name"); require(visibility, "visibility");
            modifiers = modifiers.stream().distinct().sorted().toList();
            requirementRefs = requirementRefs.stream().distinct().sorted().toList();
            if (sourceOrderOrdinal < 0 || (implicit && declarationSpan != null)
                    || (!implicit && declarationSpan == null)
                    || ((declarationSpan == null) != (exactSourceSlice == null))
                    || ((nameSpan == null) != (exactNameSlice == null))
                    || ((returnTypeSyntax == null) != (returnTypeSpan == null)))
                throw new IllegalArgumentException("Invalid Java extension declaration provenance");
            if (returnTypeSpan != null && (declarationSpan == null
                    || !returnTypeSpan.fileId().equals(declarationSpan.fileId())
                    || returnTypeSpan.startUtf8Byte() < declarationSpan.startUtf8Byte()
                    || returnTypeSpan.endUtf8Byte() > declarationSpan.endUtf8Byte()
                    || (nameSpan != null && returnTypeSpan.endUtf8Byte() > nameSpan.startUtf8Byte())))
                throw new IllegalArgumentException("Invalid Java return-type source provenance");
        }
        @Override public int compareTo(DeclarationFact other) { return id.compareTo(other.id); }
    }

    public record StructuralRelationFact(
            String id, String semanticKey, String kind, String sourceDeclarationId, String requestedTarget,
            String resolutionStatus, String resolvedTarget, SourceSpan span, String exactSourceSlice,
            String terminal, List<String> diagnosticIds,
            List<String> requirementRefs) implements Comparable<StructuralRelationFact> {
        public StructuralRelationFact {
            require(id, "id"); require(semanticKey, "semanticKey"); require(kind, "kind");
            require(sourceDeclarationId, "sourceDeclarationId"); require(requestedTarget, "requestedTarget");
            requireResolutionStatus(resolutionStatus); require(terminal, "terminal");
            if (span == null || blank(exactSourceSlice))
                throw new IllegalArgumentException("Structural relation source evidence is required");
            diagnosticIds = diagnosticIds.stream().distinct().sorted().toList();
            requirementRefs = requirementRefs.stream().distinct().sorted().toList();
        }
        @Override public int compareTo(StructuralRelationFact other) { return id.compareTo(other.id); }
    }

    public record AnnotationTargetFact(
            String id, String semanticKey, String targetId, String targetKind, String annotationType,
            String resolutionStatus, String resolvedTarget, SourceSpan span, String exactSourceSlice,
            String terminal, List<String> requirementRefs) implements Comparable<AnnotationTargetFact> {
        public AnnotationTargetFact {
            require(id, "id"); require(semanticKey, "semanticKey"); require(targetId, "targetId");
            require(targetKind, "targetKind"); require(annotationType, "annotationType");
            requireResolutionStatus(resolutionStatus); require(terminal, "terminal");
            if (span == null || blank(exactSourceSlice))
                throw new IllegalArgumentException("Annotation target source evidence is required");
            requirementRefs = requirementRefs.stream().distinct().sorted().toList();
        }
        @Override public int compareTo(AnnotationTargetFact other) { return id.compareTo(other.id); }
    }

    public record InvocationDetailFact(
            String id, String semanticKey, String baseInvocationSiteId, String exactKind,
            String constructedTypeSyntax, SourceSpan constructedTypeSpan, String exactTypeSlice,
            List<String> requirementRefs) implements Comparable<InvocationDetailFact> {
        public InvocationDetailFact {
            require(id, "id"); require(semanticKey, "semanticKey");
            require(baseInvocationSiteId, "baseInvocationSiteId"); require(exactKind, "exactKind");
            if ((constructedTypeSpan == null) != (exactTypeSlice == null)
                    || (constructedTypeSyntax == null) != (constructedTypeSpan == null))
                throw new IllegalArgumentException("Constructed type evidence must be complete");
            requirementRefs = requirementRefs.stream().distinct().sorted().toList();
        }
        @Override public int compareTo(InvocationDetailFact other) { return id.compareTo(other.id); }
    }

    public record NativeCandidateEvidence(String family, String candidateSha256)
            implements Comparable<NativeCandidateEvidence> {
        public NativeCandidateEvidence {
            require(family, "family");
            if (candidateSha256 == null || !candidateSha256.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("Native candidate SHA-256 is required");
        }
        @Override public int compareTo(NativeCandidateEvidence other) {
            int compared = family.compareTo(other.family);
            return compared != 0 ? compared : candidateSha256.compareTo(other.candidateSha256);
        }
    }

    public record GeneratedSourceProvenanceFact(
            String contractVersion,
            String generatedJavaAdmissionPolicy,
            boolean annotationProcessorExecution,
            List<ProcessorArtifact> processorArtifacts,
            List<String> generatedSourceRoots,
            List<String> observedGeneratedJavaPaths,
            int observedGeneratedJavaCount,
            List<String> expectedUnmaterializedTargets,
            int expectedUnmaterializedGeneratedMemberCount,
            String completenessState,
            String diagnosticCode,
            String provenanceSha256) {
        public GeneratedSourceProvenanceFact {
            require(contractVersion, "contractVersion");
            require(generatedJavaAdmissionPolicy, "generatedJavaAdmissionPolicy");
            processorArtifacts = processorArtifacts.stream().distinct().sorted().toList();
            generatedSourceRoots = generatedSourceRoots.stream().distinct().sorted().toList();
            observedGeneratedJavaPaths = observedGeneratedJavaPaths.stream()
                    .distinct().sorted().toList();
            expectedUnmaterializedTargets = expectedUnmaterializedTargets.stream()
                    .map(JavaStaticSemanticsExtension::requiredText).distinct().sorted().toList();
            if (observedGeneratedJavaCount != observedGeneratedJavaPaths.size()
                    || expectedUnmaterializedGeneratedMemberCount
                    != expectedUnmaterializedTargets.size())
                throw new IllegalArgumentException("Generated-source counts are not derived");
            require(completenessState, "completenessState");
            require(provenanceSha256, "provenanceSha256");
            boolean gap = !processorArtifacts.isEmpty();
            if (gap != "M2M-GENERATED-SOURCE-GAP".equals(diagnosticCode)
                    || (!gap && !expectedUnmaterializedTargets.isEmpty()))
                throw new IllegalArgumentException(
                        "Generated-source gap diagnostic differs from processor evidence");
        }

        public static GeneratedSourceProvenanceFact from(
                GeneratedSourceProvenanceManifest manifest, List<String> expectedTargets) {
            List<String> expected = manifest.hasUnmaterializedProcessorEffects()
                    ? expectedTargets.stream().distinct().sorted().toList() : List.of();
            return new GeneratedSourceProvenanceFact(manifest.contractVersion(),
                    manifest.generatedJavaAdmissionPolicy(), manifest.annotationProcessorExecution(),
                    manifest.processorArtifacts(), manifest.generatedSourceRoots(),
                    manifest.observedGeneratedJavaPaths(), manifest.observedGeneratedJavaCount(),
                    expected, expected.size(),
                    manifest.completenessState(), manifest.hasUnmaterializedProcessorEffects()
                    ? "M2M-GENERATED-SOURCE-GAP" : null, manifest.provenanceSha256());
        }
    }

    public record FamilyCoverage(
            String family, long observedNative, long emitted, long droppedExplicit, long skippedByPolicy,
            long unresolvedTerminal, long ambiguousTerminal, long externalTerminal, long unsupportedTerminal,
            long unobservable, long terminalCount, long silentLoss) implements Comparable<FamilyCoverage> {
        public FamilyCoverage {
            require(family, "family");
            long[] counts = {observedNative, emitted, droppedExplicit, skippedByPolicy, unresolvedTerminal,
                    ambiguousTerminal, externalTerminal, unsupportedTerminal, unobservable, terminalCount, silentLoss};
            for (long count : counts) if (count < 0) throw new IllegalArgumentException("Negative coverage count");
            long derivedTerminal = Math.addExact(Math.addExact(Math.addExact(emitted, droppedExplicit),
                    Math.addExact(skippedByPolicy, unresolvedTerminal)), Math.addExact(
                    Math.addExact(ambiguousTerminal, externalTerminal),
                    Math.addExact(unsupportedTerminal, unobservable)));
            if (terminalCount != derivedTerminal || silentLoss != observedNative - terminalCount)
                throw new IllegalArgumentException("Java extension family coverage is not numerically derived");
        }
        @Override public int compareTo(FamilyCoverage other) { return family.compareTo(other.family); }
    }

    public static List<FamilyCoverage> coverage(Map<String, List<String>> terminalsByFamily) {
        List<NativeCandidateEvidence> nativeEvidence = new ArrayList<>();
        new TreeMap<>(terminalsByFamily).forEach((family, terminals) -> {
            for (int index = 0; index < terminals.size(); index++)
                nativeEvidence.add(new NativeCandidateEvidence(family,
                        org.mono2micro.parser.contract.Hashing.sha256Hex(
                                "compatibility-native-candidate\n" + family + "\n" + index)));
        });
        return coverage(nativeEvidence, terminalsByFamily);
    }

    public static List<FamilyCoverage> coverage(
            List<NativeCandidateEvidence> nativeCandidateUniverse,
            Map<String, List<String>> terminalsByFamily) {
        List<FamilyCoverage> result = new ArrayList<>();
        Set<String> families = new java.util.TreeSet<>(terminalsByFamily.keySet());
        nativeCandidateUniverse.forEach(candidate -> families.add(candidate.family()));
        families.forEach(family -> {
            List<String> terminals = terminalsByFamily.getOrDefault(family, List.of());
            long observedNative = nativeCandidateUniverse.stream()
                    .filter(candidate -> family.equals(candidate.family())).count();
            long terminalCount = terminals.size();
            result.add(new FamilyCoverage(family,
                observedNative, count(terminals, "EMITTED"), count(terminals, "DROPPED_EXPLICIT"),
                count(terminals, "SKIPPED_BY_POLICY"), count(terminals, "UNRESOLVED_TERMINAL"),
                count(terminals, "AMBIGUOUS_TERMINAL"), count(terminals, "EXTERNAL_TERMINAL"),
                count(terminals, "UNSUPPORTED_TERMINAL"), count(terminals, "UNOBSERVABLE"),
                terminalCount, observedNative - terminalCount));
        });
        return List.copyOf(result);
    }

    private static List<NativeCandidateEvidence> nativeEvidence(
            List<DeclarationFact> declarations, List<StructuralRelationFact> relations,
            List<AnnotationTargetFact> annotations, List<InvocationDetailFact> invocations) {
        List<NativeCandidateEvidence> evidence = new ArrayList<>();
        declarations.forEach(value -> evidence.add(new NativeCandidateEvidence(
                "declaration." + value.kind(), org.mono2micro.parser.contract.Hashing.sha256Hex(
                "compatibility-native-declaration\n" + value.id()))));
        relations.forEach(value -> evidence.add(new NativeCandidateEvidence(
                "relation." + value.kind(), org.mono2micro.parser.contract.Hashing.sha256Hex(
                "compatibility-native-relation\n" + value.id()))));
        annotations.forEach(value -> evidence.add(new NativeCandidateEvidence(
                "annotation.target", org.mono2micro.parser.contract.Hashing.sha256Hex(
                "compatibility-native-annotation\n" + value.id()))));
        invocations.forEach(value -> evidence.add(new NativeCandidateEvidence(
                "invocation.detail", org.mono2micro.parser.contract.Hashing.sha256Hex(
                "compatibility-native-invocation\n" + value.id()))));
        return List.copyOf(evidence);
    }

    private static long count(List<String> values, String expected) {
        return values.stream().filter(expected::equals).count();
    }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static String requiredText(String value) { require(value, "value"); return value; }
    private static void require(String value, String name) {
        if (blank(value)) throw new IllegalArgumentException(name + " is required");
    }
    private static void requireResolutionStatus(String value) {
        require(value, "resolutionStatus");
        if (!RESOLUTION_STATUSES.contains(value)) {
            throw new IllegalArgumentException("Unknown Java extension resolution status: " + value);
        }
    }
}
