package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.coverage.CandidateKey;
import org.mono2micro.parser.coverage.CoverageEvent;
import org.mono2micro.parser.coverage.CoverageSummary;
import org.mono2micro.parser.orchestration.AggregatedPreLocalizationBundle;
import org.mono2micro.parser.orchestration.PreLocalizationAnalysisResult;
import org.mono2micro.parser.orchestration.PreLocalizationBundle;
import org.mono2micro.parser.representation.LexicalFactRecord;
import org.mono2micro.parser.representation.RelationRecord;
import org.mono2micro.parser.representation.FieldRecord;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.validation.JsonSemanticInvariantValidator;
import org.mono2micro.parser.validation.SemanticInvariantValidator;
import org.mono2micro.parser.validation.SchemaValidator;
import org.mono2micro.parser.schema.SchemaRegistry;

class ValidatorParityTest {
    /**
     * The canonical declaration identity of {@code api.Target}, the type declared in the excluded
     * build unit {@code modules/lib} of the B02 topology. It is an exact identity, not a spelling:
     * the control never selects a target by descriptor.
     */
    private static final String EXCLUDED_TARGET_DECLARATION =
            "type:f9be941bd33b2685171ad325df4fb10d9dea8556d45aa32592d9bae9be09cb4a";

    @TempDir Path temporary;
    private final Path fixture = Path.of("..", "fixtures", "B06-neutral-export")
            .toAbsolutePath().normalize();

    @Test void preLocalizationApiCannotExposeCanonicalBytesOrTheUnderlyingBundle() {
        assertThat(java.util.Arrays.stream(
                        PreLocalizationAnalysisResult.Completed.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getType).toList())
                .doesNotContain(RepresentationBundle.class,
                        org.mono2micro.parser.serialization.SerializedBundle.class);
        assertThat(java.util.Arrays.stream(PreLocalizationBundle.class.getMethods())
                .filter(method -> method.getDeclaringClass() == PreLocalizationBundle.class)
                .map(java.lang.reflect.Method::getReturnType).toList())
                .doesNotContain(RepresentationBundle.class,
                        org.mono2micro.parser.serialization.SerializedBundle.class);
        assertThat(java.util.Arrays.stream(PreLocalizationBundle.class.getDeclaredConstructors()))
                .allMatch(constructor -> !Modifier.isPublic(constructor.getModifiers()));
        assertThat(java.util.Arrays.stream(AggregatedPreLocalizationBundle.class.getMethods())
                .filter(method -> method.getDeclaringClass()
                        == AggregatedPreLocalizationBundle.class)
                .map(java.lang.reflect.Method::getReturnType).toList())
                .doesNotContain(RepresentationBundle.class,
                        org.mono2micro.parser.serialization.SerializedBundle.class);
        assertThat(java.util.Arrays.stream(
                        AggregatedPreLocalizationBundle.class.getDeclaredConstructors()))
                .allMatch(constructor -> !Modifier.isPublic(constructor.getModifiers()));
    }

    @Test void finalExecutionReportIsBoundToThePublishedAggregateBytes() throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixture));

        assertThat(completed.executionReport().resultHash())
                .isEqualTo(completed.serialized().resultHash());
        assertThat(completed.executionReport().completedAt())
                .isAfterOrEqualTo(completed.executionReport().startedAt());
    }

    @Test void filePublicationSupportsShortNamesAndNeverClobbersAnExistingTarget() throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixture));
        BundleSerializer serializer = new BundleSerializer();
        Path shortTarget = temporary.resolve("x");

        var written = serializer.serializeTo(completed.bundle(), shortTarget);
        assertThat(shortTarget).exists();
        assertThat(written.resultHash())
                .isEqualTo(org.mono2micro.parser.contract.Hashing.sha256HexOfFile(shortTarget));

        Path sentinel = temporary.resolve("sentinel.json");
        Files.writeString(sentinel, "authority-sentinel", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> serializer.serializeTo(completed.bundle(), sentinel))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("target already exists");
        assertThat(Files.readString(sentinel, StandardCharsets.UTF_8)).isEqualTo("authority-sentinel");
        try (var entries = Files.list(temporary)) {
            assertThat(entries.map(path -> path.getFileName().toString()).toList())
                    .noneMatch(name -> name.endsWith(".validating"));
        }
    }

    @Test void typedAndJsonValidatorsAcceptTheSameValidBundleAndRejectSiteRelationTargetDisagreement() throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixture));
        RepresentationBundle valid = completed.bundle();
        var validJson = new BundleSerializer().readValidated(completed.serialized().bytes());

        assertThat(new SemanticInvariantValidator().validate(valid).valid()).isTrue();
        assertThat(new JsonSemanticInvariantValidator().validate(validJson).valid()).isTrue();

        var relations = new ArrayList<>(valid.relations());
        int invocationIndex = -1;
        for (int index = 0; index < relations.size(); index++)
            if ("INVOKES_DECLARED".equals(relations.get(index).kind())) { invocationIndex = index; break; }
        RelationRecord original = relations.get(invocationIndex);
        relations.set(invocationIndex, new RelationRecord(original.id(), original.semanticKey(), original.kind(),
                original.sourceId(), new SymbolReference.Unresolved("different()", "EXECUTABLE"),
                original.siteId(), original.occurrenceIndex(), original.evidenceChannel(),
                original.declaredTarget(), original.requirementRefs()));
        RepresentationBundle invalidTyped = copy(valid, relations);
        var invalidJson = new BundleMutator().mutate(validJson, BundleMutation.DISAGREE_SITE_RELATION_TARGET);

        var typedReport = new SemanticInvariantValidator().validate(invalidTyped);
        var jsonReport = new JsonSemanticInvariantValidator().validate(invalidJson);
        assertThat(typedReport.valid()).isFalse();
        assertThat(jsonReport.valid()).isFalse();
        assertThat(typedReport.errors()).anyMatch(error -> error.contains("disagrees with its InvocationSite"));
        assertThat(jsonReport.errors()).anyMatch(error -> error.contains("disagrees with its InvocationSite"));
    }

    @Test void canonicalCoverageKeysAreRecordIdsAndCollisionsFailBothValidators() throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixture));
        RepresentationBundle valid = completed.bundle();
        var relationIds = valid.relations().stream().filter(value -> !"INVOKES_DECLARED".equals(value.kind()))
                .map(RelationRecord::id).collect(java.util.stream.Collectors.toSet());
        assertThat(valid.coverage().events()).filteredOn(event ->
                        event.candidate().dimension().name().equals("RELATION")
                                && event.candidate().kind().equals("relation.declaration"))
                .allSatisfy(event -> assertThat(event.candidate().sourceKey()).isIn(relationIds));

        var events = new ArrayList<>(valid.coverage().events());
        int first = -1;
        int second = -1;
        for (int index = 0; index < events.size(); index++) {
            var candidate = events.get(index).candidate();
            if (candidate.dimension().name().equals("RELATION")
                    && candidate.kind().equals("relation.declaration")) {
                if (first < 0) first = index; else { second = index; break; }
            }
        }
        CoverageEvent original = events.get(second);
        events.set(second, new CoverageEvent(new CandidateKey(original.candidate().dimension(),
                original.candidate().kind(), events.get(first).candidate().sourceKey()), original.terminalState(),
                original.causeCode(), original.diagnosticIds()));
        CoverageSummary coverage = valid.coverage();
        var collided = new CoverageSummary(coverage.contractVersion(), coverage.observedCandidates(),
                coverage.terminalCandidates(), coverage.terminalBuckets(), coverage.unobservableDenominators(),
                coverage.conserved(), events, coverage.denominatorDefinitions(), coverage.conservationChecks(),
                coverage.silentLossCount(), coverage.invariantStatus(), coverage.requirementRefs());
        RepresentationBundle invalidTyped = copy(valid, collided);

        var invalidJson = new BundleSerializer().readValidated(completed.serialized().bytes()).deepCopy();
        com.fasterxml.jackson.databind.node.ArrayNode jsonEvents =
                (com.fasterxml.jackson.databind.node.ArrayNode) invalidJson.path("coverage").path("events");
        com.fasterxml.jackson.databind.node.ObjectNode firstCandidate = null;
        com.fasterxml.jackson.databind.node.ObjectNode secondCandidate = null;
        for (var event : jsonEvents) {
            var candidate = (com.fasterxml.jackson.databind.node.ObjectNode) event.path("candidate");
            if (candidate.path("dimension").asText().equals("RELATION")
                    && candidate.path("kind").asText().equals("relation.declaration")) {
                if (firstCandidate == null) firstCandidate = candidate; else { secondCandidate = candidate; break; }
            }
        }
        secondCandidate.put("source_key", firstCandidate.path("source_key").asText());

        assertThat(new SemanticInvariantValidator().validate(invalidTyped).errors())
                .anyMatch(error -> error.contains("Duplicate coverage candidate"));
        assertThat(new JsonSemanticInvariantValidator().validate(invalidJson).errors())
                .anyMatch(error -> error.contains("Duplicate coverage candidate"));
    }

    @Test void projectExcludedRootClosureIsRequiredBySchemaAndBothSemanticValidators() throws Exception {
        Path b02 = Path.of("..", "fixtures", "B02-missing-module").toAbsolutePath().normalize();
        var execution = new SyntheticFixtureExecutor().executeTopology(
                new SyntheticFixtureLoader().loadTopology(b02, "excluded-module"));
        RepresentationBundle valid = execution.bundle();
        com.fasterxml.jackson.databind.JsonNode validJson = new BundleSerializer().readValidated(
                new BundleSerializer().serialize(valid).bytes());
        assertThat(new SemanticInvariantValidator().validate(valid).valid()).isTrue();
        assertThat(new JsonSemanticInvariantValidator().validate(validJson).valid()).isTrue();

        // The producer emits an EXCLUDED field resolution with no target, because a per-file bundle
        // cannot see a source root that belongs to another build unit, and a descriptor is not exact
        // evidence of an excluded declaration. The exact project-excluded target is therefore
        // registered here explicitly: the canonical declaration identity of api.Target and the
        // canonical identity of the excluded root that the run-level bundle actually carries. The
        // exact form is required to be accepted by both validators and by the schema before any
        // negative control mutates it.
        String excludedRoot = valid.sourceRoots().stream()
                .filter(root -> "EXCLUDED".equals(root.inclusionState()))
                .map(root -> root.id()).findFirst().orElseThrow();
        FieldRecord emitted = valid.fields().stream()
                .filter(field -> field.declaredType().target() == null)
                .filter(field -> "api.Target".equals(field.declaredTypeSyntax()))
                .findFirst().orElseThrow();
        var exactTarget = new SymbolReference.ProjectExcluded(
                EXCLUDED_TARGET_DECLARATION, excludedRoot, "api.Target");
        var emittedResolution = emitted.declaredType();
        FieldRecord exactField = new FieldRecord(emitted.entityId(), emitted.ownerTypeId(),
                emitted.sourceOrderOrdinal(), emitted.declaredTypeSyntax(),
                ResolutionResult.<SymbolReference>resolved(
                                ResolutionStatus.RESOLVED_PROJECT_EXCLUDED, exactTarget, "api.Target")
                        .withTypeEvidence(emittedResolution.declaringTypeReference(),
                                emittedResolution.receiverTypeReference(),
                                emittedResolution.nativeEvidenceReference()),
                emitted.declarationSpan(), emitted.exactSourceSlice(), emitted.origin(),
                emitted.requirementRefs());
        var exactFields = new ArrayList<>(valid.fields());
        exactFields.set(exactFields.indexOf(emitted), exactField);
        valid = copyFields(valid, exactFields);
        validJson = new BundleSerializer().readValidated(
                new BundleSerializer().serialize(valid).bytes());
        assertThat(new SemanticInvariantValidator().validate(valid).valid()).isTrue();
        assertThat(new JsonSemanticInvariantValidator().validate(validJson).valid()).isTrue();
        assertThat(new SchemaValidator(new SchemaRegistry()).validate(validJson).valid()).isTrue();

        FieldRecord original = exactField;
        var resolution = original.declaredType();
        var oldTarget = (SymbolReference.ProjectExcluded) resolution.target();
        String unknownRoot = "root:" + "0".repeat(64);
        var wrongTarget = new SymbolReference.ProjectExcluded(oldTarget.stableId(), unknownRoot,
                oldTarget.descriptor());
        var wrongResolution = new ResolutionResult<SymbolReference>(resolution.requested(), resolution.attempted(),
                resolution.status(), wrongTarget, resolution.candidates(), resolution.descriptor(),
                resolution.causeCode(), resolution.diagnosticIds(), resolution.declaringTypeReference(),
                resolution.receiverTypeReference(), resolution.nativeEvidenceReference());
        var wrongField = new FieldRecord(original.entityId(), original.ownerTypeId(),
                original.sourceOrderOrdinal(), original.declaredTypeSyntax(), wrongResolution,
                original.declarationSpan(), original.exactSourceSlice(), original.origin(),
                original.requirementRefs());
        var typedFields = new ArrayList<>(valid.fields());
        typedFields.set(typedFields.indexOf(original), wrongField);
        assertThat(new SemanticInvariantValidator().validate(copyFields(valid, typedFields)).errors())
                .anyMatch(error -> error.contains("PROJECT_EXCLUDED scope_root_id is unknown"));

        var unknownJson = validJson.deepCopy();
        com.fasterxml.jackson.databind.node.ObjectNode jsonTarget = projectExcludedTarget(unknownJson);
        jsonTarget.put("scope_root_id", unknownRoot);
        assertThat(new JsonSemanticInvariantValidator().validate(unknownJson).errors())
                .anyMatch(error -> error.contains("PROJECT_EXCLUDED scope_root_id")
                        && (error.contains("unknown") || error.contains("absent")));

        String includedRoot = null;
        for (var root : validJson.path("source_roots")) {
            if ("INCLUDED".equals(root.path("inclusion_state").asText())) {
                includedRoot = root.path("id").asText();
                break;
            }
        }
        assertThat(includedRoot).isNotBlank();
        var includedJson = validJson.deepCopy();
        projectExcludedTarget(includedJson).put("scope_root_id", includedRoot);
        assertThat(new JsonSemanticInvariantValidator().validate(includedJson).errors())
                .anyMatch(error -> error.contains("PROJECT_EXCLUDED root is not EXCLUDED"));

        var missingJson = validJson.deepCopy();
        projectExcludedTarget(missingJson).remove("scope_root_id");
        assertThat(new SchemaValidator(new SchemaRegistry()).validate(missingJson).valid()).isFalse();
    }

    @Test void emittedInvocationCoverageEventsConserveExactlyAgainstCanonicalRelationFacts() throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixture));
        RepresentationBundle bundle = completed.bundle();

        long facts = bundle.relations().stream()
                .filter(relation -> "INVOKES_DECLARED".equals(relation.kind())).count();
        long events = bundle.coverage().events().stream()
                .filter(event -> event.candidate().kind().equals("relation.invocation")).count();

        assertThat(facts).isPositive().isEqualTo(events);
        assertThat(new SemanticInvariantValidator().validate(bundle).valid()).isTrue();
        assertThat(new JsonSemanticInvariantValidator().validate(
                new BundleSerializer().readValidated(completed.serialized().bytes())).valid()).isTrue();
    }

    @Test void anonymousConstructorLossRequiresItsExactOwnerCauseAndDiagnostic() throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixture));
        var valid = completed.bundle();
        var gaps = valid.coverage().events().stream().filter(e ->
                "ANONYMOUS_CONSTRUCTOR_NOT_MATERIALIZED".equals(e.causeCode())).toList();
        assertThat(gaps).hasSize(1);
        var gap = gaps.getFirst();
        assertThat(gap.terminalState()).isEqualTo(org.mono2micro.parser.coverage.TerminalState.DROPPED_EXPLICIT);
        assertThat(valid.javaTypes()).filteredOn(t -> "ANONYMOUS".equals(t.nestingKind()))
                .singleElement().satisfies(t -> assertThat(gap.candidate().sourceKey()).isEqualTo(t.entityId() + "#<init>"));
        for (String mutation : java.util.List.of("owner", "cause", "diagnostic")) {
            var candidate = mutation.equals("owner") ? new CandidateKey(gap.candidate().dimension(),
                    gap.candidate().kind(), "type:" + "0".repeat(64) + "#<init>") : gap.candidate();
            var changed = new CoverageEvent(candidate, gap.terminalState(),
                    mutation.equals("cause") ? "UNEXPLAINED_GAP" : gap.causeCode(),
                    mutation.equals("diagnostic") ? java.util.List.of("diagnostic:unlinked-constructor-gap") : gap.diagnosticIds());
            var events = valid.coverage().events().stream().map(e -> e == gap ? changed : e).toList();
            var c = valid.coverage();
            var invalid = copy(valid, new CoverageSummary(c.contractVersion(), c.observedCandidates(),
                    c.terminalCandidates(), c.terminalBuckets(), c.unobservableDenominators(), c.conserved(),
                    events, c.denominatorDefinitions(), c.conservationChecks(), c.silentLossCount(),
                    c.invariantStatus(), c.requirementRefs()));
            assertThat(new SemanticInvariantValidator().validate(invalid).errors())
                    .anyMatch(e -> e.contains("Coverage event/fact mismatch for entity.declaration"));
            var json = new BundleSerializer().readValidated(completed.serialized().bytes()).deepCopy();
            for (var event : json.path("coverage").path("events")) {
                if (!event.path("candidate").path("source_key").asText().equals(gap.candidate().sourceKey())) continue;
                var node = (com.fasterxml.jackson.databind.node.ObjectNode) event;
                if (mutation.equals("owner")) ((com.fasterxml.jackson.databind.node.ObjectNode) node.path("candidate"))
                        .put("source_key", candidate.sourceKey());
                if (mutation.equals("cause")) node.put("cause_code", changed.causeCode());
                if (mutation.equals("diagnostic")) node.putArray("diagnostic_ids").add("diagnostic:unlinked-constructor-gap");
            }
            assertThat(new JsonSemanticInvariantValidator().validate(json).errors())
                    .anyMatch(e -> e.contains("Coverage event/fact mismatch for entity.declaration"));
        }
    }

    @Test void missingInvocationFactsStillFailBothValidators() throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixture));
        RepresentationBundle valid = completed.bundle();
        var relations = new ArrayList<>(valid.relations());
        int typedIndex = -1;
        for (int index = 0; index < relations.size(); index++) {
            if ("INVOKES_DECLARED".equals(relations.get(index).kind())) {
                typedIndex = index;
                break;
            }
        }
        assertThat(typedIndex).isNotNegative();
        relations.remove(typedIndex);

        var invalidJson = new BundleSerializer().readValidated(completed.serialized().bytes()).deepCopy();
        var jsonRelations = (com.fasterxml.jackson.databind.node.ArrayNode) invalidJson.path("relations");
        int jsonIndex = -1;
        for (int index = 0; index < jsonRelations.size(); index++) {
            if ("INVOKES_DECLARED".equals(jsonRelations.get(index).path("kind").asText())) {
                jsonIndex = index;
                break;
            }
        }
        assertThat(jsonIndex).isNotNegative();
        jsonRelations.remove(jsonIndex);

        assertThat(new SemanticInvariantValidator().validate(copy(valid, relations)).errors())
                .anyMatch(error -> error.contains("Coverage event/fact mismatch for relation.invocation"));
        assertThat(new JsonSemanticInvariantValidator().validate(invalidJson).errors())
                .anyMatch(error -> error.contains("Coverage event/fact mismatch for relation.invocation"));
    }

    @Test void unknownCanonicalCoverageKindsStillFailBothValidators() throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixture));
        RepresentationBundle valid = completed.bundle();
        var events = new ArrayList<>(valid.coverage().events());
        int typedIndex = -1;
        for (int index = 0; index < events.size(); index++) {
            if (events.get(index).candidate().kind().equals("relation.invocation")) {
                typedIndex = index;
                break;
            }
        }
        assertThat(typedIndex).isNotNegative();
        CoverageEvent original = events.get(typedIndex);
        events.set(typedIndex, new CoverageEvent(new CandidateKey(original.candidate().dimension(),
                "relation.unknown", original.candidate().sourceKey()), original.terminalState(),
                original.causeCode(), original.diagnosticIds()));
        CoverageSummary oldCoverage = valid.coverage();
        var definitions = new java.util.TreeMap<>(oldCoverage.denominatorDefinitions());
        long invocationCount = oldCoverage.events().stream()
                .filter(event -> "relation.invocation".equals(event.candidate().kind())).count();
        definitions.put("relation.invocation", "count=" + (invocationCount - 1));
        definitions.put("relation.unknown", "count=1");
        var checks = new java.util.TreeMap<>(oldCoverage.conservationChecks());
        checks.put("relation.unknown", true);
        CoverageSummary unknownCoverage = new CoverageSummary(oldCoverage.contractVersion(),
                oldCoverage.observedCandidates(), oldCoverage.terminalCandidates(),
                CoverageSummary.terminalBucketsFor(events), oldCoverage.unobservableDenominators(),
                oldCoverage.conserved(), events, definitions,
                checks, oldCoverage.silentLossCount(),
                oldCoverage.invariantStatus(), oldCoverage.requirementRefs());

        var invalidJson = new BundleSerializer().readValidated(completed.serialized().bytes()).deepCopy();
        for (var event : invalidJson.path("coverage").path("events")) {
            var candidate = (com.fasterxml.jackson.databind.node.ObjectNode) event.path("candidate");
            if (candidate.path("kind").asText().equals("relation.invocation")) {
                candidate.put("kind", "relation.unknown");
                break;
            }
        }

        assertThat(new SemanticInvariantValidator().validate(copy(valid, unknownCoverage)).errors())
                .anyMatch(error -> error.contains("Unknown canonical coverage candidate kind: relation.unknown"));
        assertThat(new JsonSemanticInvariantValidator().validate(invalidJson).errors())
                .anyMatch(error -> error.contains("Unknown canonical coverage candidate kind: relation.unknown"));
    }

    @Test void duplicateDiagnosticAggregationRemainsRejectedByBothValidators() throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixture));
        RepresentationBundle valid = completed.bundle();
        assertThat(valid.diagnostics()).isNotEmpty();
        var diagnostics = new ArrayList<>(valid.diagnostics());
        diagnostics.add(valid.diagnostics().getFirst());

        var invalidJson = new BundleSerializer().readValidated(completed.serialized().bytes()).deepCopy();
        var jsonDiagnostics = (com.fasterxml.jackson.databind.node.ArrayNode) invalidJson.path("diagnostics");
        jsonDiagnostics.add(jsonDiagnostics.get(0).deepCopy());

        assertThat(new SemanticInvariantValidator().validate(copyDiagnostics(valid, diagnostics)).errors())
                .anyMatch(error -> error.contains("Duplicate diagnostic id"));
        assertThat(new JsonSemanticInvariantValidator().validate(invalidJson).errors())
                .anyMatch(error -> error.contains("Duplicate id: diagnostic:"));
    }

    @Test void staleDiagnosticIdentityIsRejectedByBothValidators() throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixture));
        RepresentationBundle valid = completed.bundle();
        var original = valid.diagnostics().getFirst();
        var stale = new org.mono2micro.parser.diagnostics.DiagnosticRecord(
                "diagnostic:" + "0".repeat(64), original.code(), original.category(), original.severity(),
                original.stage(), original.location(), original.parameters(), original.relatedFactIds(),
                original.disposition(), original.requirementRefs());
        var typedDiagnostics = new ArrayList<>(valid.diagnostics());
        typedDiagnostics.set(0, stale);
        var invalidJson = new BundleSerializer().readValidated(completed.serialized().bytes()).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) invalidJson.path("diagnostics").get(0))
                .put("diagnostic_id", stale.diagnosticId());

        assertThat(new SemanticInvariantValidator().validate(copyDiagnostics(valid, typedDiagnostics)).errors())
                .anyMatch(error -> error.contains("Diagnostic ID is not recomputable"));
        assertThat(new JsonSemanticInvariantValidator().validate(invalidJson).errors())
                .anyMatch(error -> error.contains("Diagnostic ID is not recomputable"));
    }

    @Test void validatorsRetainOnlyConfigurationAndMalformedSourceBytesFailClosed() throws Exception {
        for (Class<?> validator : java.util.List.of(SemanticInvariantValidator.class,
                JsonSemanticInvariantValidator.class)) {
            var expectedConfiguration = validator == SemanticInvariantValidator.class
                    ? java.util.List.of("java.util.Set", "boolean", "boolean")
                    : java.util.List.of("java.util.Set");
            assertThat(java.util.Arrays.stream(validator.getDeclaredFields())
                    .filter(field -> !Modifier.isStatic(field.getModifiers()))
                    .map(field -> field.getType().getName()).toList())
                    .as(validator.getSimpleName()).containsExactlyElementsOf(expectedConfiguration);
        }

        var completed = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixture));
        var malformed = new BundleSerializer().readValidated(completed.serialized().bytes()).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) malformed.path("source_files").get(0))
                .put("original_content_base64", "%%%not-base64%%%");
        assertThat(new JsonSemanticInvariantValidator().validate(malformed).errors())
                .anyMatch(error -> error.toLowerCase(java.util.Locale.ROOT).contains("base64"));

        var wrongSlice = new BundleSerializer().readValidated(completed.serialized().bytes()).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) wrongSlice.path("executables").get(0))
                .put("exact_source_slice", "not the claimed source range");
        assertThat(new JsonSemanticInvariantValidator().validate(wrongSlice).errors())
                .anyMatch(error -> error.toLowerCase(java.util.Locale.ROOT)
                        .contains("exact source slice"));

        var malformedUnicodeSlice = new BundleSerializer()
                .readValidated(completed.serialized().bytes()).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) malformedUnicodeSlice.path("executables").get(0))
                .put("exact_source_slice", "\uD800");
        assertThat(new JsonSemanticInvariantValidator().validate(malformedUnicodeSlice).errors())
                .anyMatch(error -> error.toLowerCase(java.util.Locale.ROOT)
                        .contains("exact source slice"));
    }

    @Test void validatedFileReadbackCarriesTheDigestAndLengthOfTheParsedStream() throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixture));
        BundleSerializer serializer = new BundleSerializer();
        Path canonical = temporary.resolve("canonical-bundle.json");
        var written = serializer.serializeTo(completed.bundle(), canonical);

        var read = serializer.readValidatedFile(canonical);
        var streaming = serializer.readStreamingFile(canonical, java.util.Set.of());
        var inMemory = serializer.serialize(completed.bundle());

        assertThat(read.byteLength()).isEqualTo(written.byteLength())
                .isEqualTo(java.nio.file.Files.size(canonical));
        assertThat(read.sha256()).isEqualTo(written.resultHash())
                .isEqualTo(inMemory.resultHash())
                .isEqualTo(org.mono2micro.parser.contract.Hashing.sha256HexOfFile(canonical));
        assertThat(streaming.byteLength()).isEqualTo(written.byteLength());
        assertThat(streaming.sha256()).isEqualTo(written.resultHash());
        assertThat(streaming.schemaVersion()).isEqualTo("2.1");
        assertThat(streaming.sourceFiles()).hasSameSizeAs(completed.bundle().sourceFiles());
        assertThat(streaming.observedCandidates())
                .isEqualTo(completed.bundle().coverage().observedCandidates());
        assertThat(streaming.terminalCandidates())
                .isEqualTo(completed.bundle().coverage().terminalCandidates());
        assertThat(streaming.silentLossCount())
                .isEqualTo(completed.bundle().coverage().silentLossCount());
        assertThat(read.document()).isEqualTo(serializer.readValidated(written.path()));
    }

    @Test void coherentLexicalIdentitySubstitutionFailsBothValidators() throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixture));
        RepresentationBundle valid = completed.bundle();
        LexicalFactRecord original = valid.lexicalFacts().getFirst();
        String substitutedKey = original.semanticKey() + "|auditMutation=1:1";
        String substitutedId = original.id().substring(0, original.id().indexOf(':') + 1)
                + org.mono2micro.parser.contract.Hashing.sha256Hex(
                "identity-scheme=" + substitutedKey.substring(0, substitutedKey.indexOf('|'))
                        + "\n" + substitutedKey);
        LexicalFactRecord substituted = new LexicalFactRecord(
                substitutedId, substitutedKey, original.targetId(), original.fileId(), original.span(),
                original.exactSourceSlice(), original.identifierRole(), original.rawText(),
                original.requirementRefs());
        var lexicalFacts = new ArrayList<>(valid.lexicalFacts());
        lexicalFacts.set(lexicalFacts.indexOf(original), substituted);
        var events = valid.coverage().events().stream().map(event -> {
            if (!original.id().equals(event.candidate().sourceKey())) return event;
            return new CoverageEvent(new CandidateKey(event.candidate().dimension(),
                    event.candidate().kind(), substitutedId), event.terminalState(),
                    event.causeCode(), event.diagnosticIds());
        }).toList();
        CoverageSummary oldCoverage = valid.coverage();
        CoverageSummary substitutedCoverage = new CoverageSummary(oldCoverage.contractVersion(),
                oldCoverage.observedCandidates(), oldCoverage.terminalCandidates(),
                oldCoverage.terminalBuckets(), oldCoverage.unobservableDenominators(),
                oldCoverage.conserved(), events, oldCoverage.denominatorDefinitions(),
                oldCoverage.conservationChecks(), oldCoverage.silentLossCount(),
                oldCoverage.invariantStatus(), oldCoverage.requirementRefs());
        RepresentationBundle invalidTyped = copyLexicalFacts(
                valid, lexicalFacts, substitutedCoverage);

        var invalidJson = new BundleSerializer().readValidated(completed.serialized().bytes()).deepCopy();
        replaceText(invalidJson, original.id(), substitutedId);
        for (var lexical : invalidJson.path("lexical_facts")) {
            if (substitutedId.equals(lexical.path("id").asText())) {
                ((com.fasterxml.jackson.databind.node.ObjectNode) lexical)
                        .put("semantic_key", substitutedKey);
                break;
            }
        }

        assertThat(new SemanticInvariantValidator().validate(invalidTyped).errors())
                .anyMatch(error -> error.contains("LexicalFact semantic key is not reconstructable"));
        assertThat(new JsonSemanticInvariantValidator().validate(invalidJson).errors())
                .anyMatch(error -> error.contains("LexicalFact semantic key is not reconstructable"));
    }

    @Test void everyBundleValidationReaderRejectsASecondJsonRoot() throws Exception {
        var completed = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixture));
        BundleSerializer serializer = new BundleSerializer();
        byte[] firstRoot = completed.serialized().bytes();
        byte[] secondRoot = "\n{}\n".getBytes(StandardCharsets.UTF_8);
        byte[] trailing = java.util.Arrays.copyOf(firstRoot, firstRoot.length + secondRoot.length);
        System.arraycopy(secondRoot, 0, trailing, firstRoot.length, secondRoot.length);
        Path canonical = temporary.resolve("trailing-canonical-bundle.json");
        Files.write(canonical, trailing);

        assertThatThrownBy(() -> serializer.readValidated(trailing))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> serializer.readValidated(canonical))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> serializer.readValidatedFile(canonical))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> serializer.readStreamingFile(canonical, java.util.Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private RepresentationBundle copy(RepresentationBundle bundle, java.util.List<RelationRecord> relations) {
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), bundle.scopeDecisions(), bundle.sourceFiles(), bundle.entities(),
                bundle.javaTypes(), bundle.executables(), bundle.fields(), bundle.annotationFacts(),
                bundle.lexicalFacts(), bundle.commentFacts(), bundle.invocationSites(), relations,
                bundle.diagnostics(), bundle.coverage(), bundle.extensions());
    }

    private RepresentationBundle copy(RepresentationBundle bundle, CoverageSummary coverage) {
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), bundle.scopeDecisions(), bundle.sourceFiles(), bundle.entities(),
                bundle.javaTypes(), bundle.executables(), bundle.fields(), bundle.annotationFacts(),
                bundle.lexicalFacts(), bundle.commentFacts(), bundle.invocationSites(), bundle.relations(),
                bundle.diagnostics(), coverage, bundle.extensions());
    }

    private RepresentationBundle copyFields(RepresentationBundle bundle, java.util.List<FieldRecord> fields) {
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), bundle.scopeDecisions(), bundle.sourceFiles(), bundle.entities(),
                bundle.javaTypes(), bundle.executables(), fields, bundle.annotationFacts(), bundle.lexicalFacts(),
                bundle.commentFacts(), bundle.invocationSites(), bundle.relations(), bundle.diagnostics(),
                bundle.coverage(), bundle.extensions());
    }

    private RepresentationBundle copyDiagnostics(
            RepresentationBundle bundle,
            java.util.List<org.mono2micro.parser.diagnostics.DiagnosticRecord> diagnostics) {
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), bundle.scopeDecisions(), bundle.sourceFiles(), bundle.entities(),
                bundle.javaTypes(), bundle.executables(), bundle.fields(), bundle.annotationFacts(),
                bundle.lexicalFacts(), bundle.commentFacts(), bundle.invocationSites(), bundle.relations(),
                diagnostics, bundle.coverage(), bundle.extensions());
    }

    private RepresentationBundle copyLexicalFacts(
            RepresentationBundle bundle, java.util.List<LexicalFactRecord> lexicalFacts,
            CoverageSummary coverage) {
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), bundle.scopeDecisions(), bundle.sourceFiles(), bundle.entities(),
                bundle.javaTypes(), bundle.executables(), bundle.fields(), bundle.annotationFacts(),
                lexicalFacts, bundle.commentFacts(), bundle.invocationSites(), bundle.relations(),
                bundle.diagnostics(), coverage, bundle.extensions());
    }

    private void replaceText(com.fasterxml.jackson.databind.JsonNode node,
                             String oldValue, String newValue) {
        if (node instanceof com.fasterxml.jackson.databind.node.ObjectNode object) {
            var names = object.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                var child = object.get(name);
                if (child.isTextual() && oldValue.equals(child.asText())) object.put(name, newValue);
                else replaceText(child, oldValue, newValue);
            }
        } else if (node instanceof com.fasterxml.jackson.databind.node.ArrayNode array) {
            for (int index = 0; index < array.size(); index++) {
                var child = array.get(index);
                if (child.isTextual() && oldValue.equals(child.asText()))
                    array.set(index, com.fasterxml.jackson.databind.node.TextNode.valueOf(newValue));
                else replaceText(child, oldValue, newValue);
            }
        }
    }

    private com.fasterxml.jackson.databind.node.ObjectNode projectExcludedTarget(
            com.fasterxml.jackson.databind.JsonNode bundle) {
        for (var field : bundle.path("fields")) {
            var target = field.path("declared_type").path("target");
            if ("PROJECT_EXCLUDED".equals(target.path("reference_kind").asText()))
                return (com.fasterxml.jackson.databind.node.ObjectNode) target;
        }
        throw new AssertionError("No PROJECT_EXCLUDED target");
    }
}
