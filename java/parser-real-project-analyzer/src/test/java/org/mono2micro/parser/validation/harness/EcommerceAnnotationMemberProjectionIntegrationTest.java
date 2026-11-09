package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mono2micro.parser.contract.*;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.coverage.CandidateKey;
import org.mono2micro.parser.coverage.CoverageDimension;
import org.mono2micro.parser.frontend.*;
import org.mono2micro.parser.frontend.jdt.JdtFrontendProvider;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.orchestration.*;
import org.mono2micro.parser.project.*;
import org.mono2micro.parser.representation.*;
import org.mono2micro.parser.representation.JavaAnnotationOccurrenceExtension.OccurrenceTerminalFact;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.scope.*;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.source.SourceDocument;
import org.mono2micro.parser.validation.JsonSemanticInvariantValidator;
import org.mono2micro.parser.validation.SemanticInvariantValidator;

class EcommerceAnnotationMemberProjectionIntegrationTest {
    private static final String SOURCE_SHA = "b8c7b59ad6cebbb8bbc5ff7a88c0f790512b9a73ede748abbe400d09613e8794";
    private static final String SOURCE_PATH = "auth-service/src/main/java/com/ecommerce/authservice/service/UserServiceImpl.java";

    @Test void annR1AndR7ExactSourceMembersCloseTypedJsonAndSourceOccurrenceProjections() throws Exception {
        Fixture fixture = analyze();
        var bundle = fixture.bundle();
        assertThat(fixture.unit().annotations()).hasSize(15);
        assertThat(fixture.unit().independentOccurrenceCensus().occurrences().stream()
                .filter(o -> o.family().startsWith("annotation.")).toList()).hasSize(21);
        assertThat(bundle.annotationFacts()).hasSize(15);
        var logAnnotations = bundle.annotationFacts().stream()
                .filter(a -> a.exactSourceSlice().startsWith("@LogPerformance")).toList();
        assertThat(logAnnotations).hasSize(2);
        for (var annotation : logAnnotations) {
            boolean register = annotation.span().startUtf8Byte() == 1492;
            assertThat(annotation.span().startUtf8Byte()).isIn(1492L, 5272L);
            assertThat(annotation.memberValues()).extracting(AnnotationValueRecord::memberName)
                    .containsExactlyElementsOf(register ? List.of("logInput", "title") : List.of("title"));
            assertThat(annotation.annotationType().status()).isEqualTo(ResolutionStatus.RECOVERED_PARTIAL);
            assertThat(annotation.annotationType().causeCode()).isEqualTo("JDT_RECOVERED_BINDING");
            assertThat(annotation.annotationType().descriptor()).isEqualTo("com.ecommerce.authservice.service.LogPerformance");
            assertThat(annotation.annotationType().nativeEvidenceReference()).isNotBlank();
            assertThat(annotation.annotationType().diagnosticIds()).isNotEmpty();
            var candidate = fixture.unit().annotations().stream()
                    .filter(a -> a.span().equals(annotation.span())).findFirst().orElseThrow();
            assertThat(candidate.memberValues()).hasSameSizeAs(annotation.memberValues());
            for (var member : annotation.memberValues()) {
                assertThat(member.origin()).isEqualTo("EXPLICIT");
                String expectedValue = member.memberName().equals("logInput") ? "true" : register ? "register user" : "list users";
                assertThat(member.normalizedValue()).isEqualTo(new LiteralAnnotationValue(
                        member.memberName().equals("logInput") ? "BOOLEAN" : "STRING", expectedValue));
                var value = candidate.memberValues().stream().filter(c -> c.memberName().equals(member.memberName())).findFirst().orElseThrow();
                assertThat(fixture.document().slice(value.memberSpan())).isEqualTo(member.memberName());
                assertThat(fixture.document().slice(value.valueSpan())).isEqualTo(member.rawExpression());
                assertThat(value.origin()).isEqualTo("EXPLICIT");
                assertThat(value.sourceKind()).isEqualTo("LITERAL");
                assertThat(member.resolution().status()).isEqualTo(ResolutionStatus.UNRESOLVED);
                assertThat(member.resolution().diagnosticIds()).isNotEmpty();
                assertThat(member.resolution().target()).isNull();
                String shared = annotation.id() + "#value:|member=" + member.memberName();
                for (var dimension : List.of(CoverageDimension.ANNOTATION, CoverageDimension.RESOLUTION)) {
                    String kind = dimension == CoverageDimension.ANNOTATION ? "annotation.value" : "resolution.candidate";
                    assertThat(bundle.coverage().events()).filteredOn(e -> e.candidate().equals(new CandidateKey(dimension, kind, shared)))
                            .singleElement().satisfies(e -> {
                                if (dimension == CoverageDimension.ANNOTATION) {
                                    // The authored literal exists even when its member binding is unresolved.
                                    assertThat(e.terminalState().name()).isEqualTo("EMITTED");
                                    assertThat(e.diagnosticIds()).isEmpty();
                                    assertThat(e.causeCode()).isNull();
                                } else {
                                    assertThat(e.terminalState().name()).isEqualTo("EMITTED_UNRESOLVED");
                                    assertThat(e.diagnosticIds()).containsExactlyElementsOf(member.resolution().diagnosticIds());
                                    assertThat(e.causeCode()).isEqualTo(member.resolution().causeCode());
                                }
                            });
                }
            }
        }
        var explicit = bundle.annotationFacts().stream().flatMap(a -> a.memberValues().stream())
                .filter(v -> v.origin().equals("EXPLICIT")).toList();
        assertThat(explicit).hasSize(3).allSatisfy(v -> assertThat(v.normalizedValue()).isInstanceOf(LiteralAnnotationValue.class));
        ExtensionRecord extension = extension(bundle);
        assertThat((List<?>) extension.payload().get("application_values")).isEmpty();
        assertThat((List<?>) extension.payload().get("default_values")).isEmpty();
        var terminals = terminals(extension);
        assertThat(terminals).hasSize(6);
        String register = entityId(bundle, "register"), findAll = entityId(bundle, "findAllUsers");
        List<String> expected = List.of(
                "annotation.member|EXPLICIT|" + register + "||1508:1513",
                "annotation.member|EXPLICIT|" + register + "||1533:1541",
                "annotation.member|EXPLICIT|" + findAll + "||5288:5293",
                "annotation.value|LITERAL|" + register + "||title|1516:1531",
                "annotation.value|LITERAL|" + register + "||logInput|1544:1548",
                "annotation.value|LITERAL|" + findAll + "||title|5296:5308");
        assertThat(terminals.stream().map(this::key).toList()).containsExactlyInAnyOrderElementsOf(expected).doesNotHaveDuplicates();
        terminals.forEach(t -> {
            assertThat(t.terminal()).isEqualTo("EMITTED");
            assertThat(fixture.document().slice(t.span())).isEqualTo(t.exactSourceSlice());
            assertThat(fixture.unit().javaStaticSemantics().annotationOccurrences()).anyMatch(c -> c.family().equals(t.family())
                    && c.exactKind().equals(t.exactKind()) && c.span().equals(t.span()) && c.ownerSuffix().equals(t.ownerSuffix()));
        });
        long expectedCount = explicit.stream().mapToLong(v -> 2).sum();
        assertThat(expectedCount).isEqualTo(6).isEqualTo(terminals.size());
        var assurance = (JavaAnnotationOccurrenceExtension.AssuranceSummary) extension.payload().get("assurance");
        assertThat(assurance.censusOccurrences()).isEqualTo(assurance.terminalOccurrences());
        assertThat(assurance.missingOccurrences() + assurance.extraOccurrences() + assurance.duplicateTerminals()
                + assurance.spanMismatches() + assurance.ownerMismatches() + assurance.kindMismatches()).isZero();
        assertThat(bundle.coverage().observedCandidates()).isEqualTo(bundle.coverage().terminalCandidates());
        assertThat(bundle.coverage().silentLossCount()).isZero();
        assertThat(new SemanticInvariantValidator().validate(bundle).errors()).isEmpty();
        var serializer = new BundleSerializer();
        byte[] serialized = serializer.serialize(bundle).bytes();
        JsonNode json = serializer.readValidated(serialized);
        assertThat(new JsonSemanticInvariantValidator().validate(json).errors()).isEmpty();
        Path output = Path.of("target/ecommerce-annotation-member-projection.json");
        Files.write(output, serialized);
        assertThat(serializer.readValidatedFile(output).document().path("annotation_facts")).hasSize(15);
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(
                Path.of("target/ecommerce-annotation-regression-accounting.json").toFile(), Map.of(
                        "source_sha256", SOURCE_SHA, "base", expectedCount, "application_contribution", 0,
                        "default_contribution", 0, "expected", expectedCount, "terminals", terminals.size(),
                        "exact_keys", expected.stream().sorted().toList(), "observed", bundle.coverage().observedCandidates(),
                        "terminal_candidates", bundle.coverage().terminalCandidates(), "silent_loss", bundle.coverage().silentLossCount()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "duplicate", "invalid-target", "invalid-slice"})
    void annR8ExistingTypedAndJsonValidatorsStillRejectInvalidTerminals(String mutation) throws Exception {
        var bundle = analyze().bundle();
        var extension = extension(bundle);
        var changed = new ArrayList<>(terminals(extension));
        var first = changed.getFirst();
        if (mutation.equals("missing")) changed.removeFirst();
        else if (mutation.equals("duplicate")) changed.add(first);
        else changed.set(0, new OccurrenceTerminalFact(first.family(), first.exactKind(),
                    mutation.equals("invalid-target") ? "exec:" + "0".repeat(64) : first.targetId(),
                    first.ownerSuffix(), first.span(), mutation.equals("invalid-slice") ? "wrong" : first.exactSourceSlice(),
                    first.syntheticKind(), first.syntheticAnchor(), first.terminal()));
        Map<String, Object> payload = new TreeMap<>(extension.payload());
        payload.put("occurrence_terminals", List.copyOf(changed));
        var replacement = new ExtensionRecord(extension.id(), extension.namespace(), extension.version(), extension.profileId(),
                extension.requiredSemantics(), extension.subjects(), extension.provenance(), extension.requirementRefs(), payload);
        var invalid = withExtensions(bundle, bundle.extensions().stream().map(e -> e == extension ? replacement : e).toList());
        var errors = new SemanticInvariantValidator().validate(invalid).errors();
        assertThat(errors).isNotEmpty();
        JsonNode json = new BundleSerializer().readValidated(new BundleSerializer().serialize(bundle).bytes());
        ObjectNode jsonPayload = (ObjectNode) java.util.stream.StreamSupport.stream(json.path("extensions").spliterator(), false)
                .filter(e -> e.path("namespace").asText().equals(JavaAnnotationOccurrenceExtension.NAMESPACE))
                .findFirst().orElseThrow().path("payload");
        var array = jsonPayload.withArray("occurrence_terminals");
        if (mutation.equals("missing")) array.remove(0);
        else if (mutation.equals("duplicate")) array.add(array.get(0).deepCopy());
        else ((ObjectNode) array.get(0)).put(mutation.equals("invalid-target") ? "target_id" : "exact_source_slice",
                    mutation.equals("invalid-target") ? "exec:" + "0".repeat(64) : "wrong");
        var jsonErrors = new JsonSemanticInvariantValidator().validate(json).errors();
        assertThat(jsonErrors).isNotEmpty();
        if (mutation.equals("missing")) {
            assertThat(errors).contains("Annotation occurrence terminal projection does not close");
            assertThat(jsonErrors).anyMatch(e -> e.contains("Annotation occurrence terminal projection does not close"));
        }
    }

    private Fixture analyze() throws Exception {
        byte[] bytes;
        try (var stream = getClass().getResourceAsStream("/ecommerce-annotation/UserServiceImpl.java")) {
            assertThat(stream).isNotNull(); bytes = stream.readAllBytes();
        }
        assertThat(bytes).hasSize(6313);
        assertThat(Hashing.sha256Hex(bytes)).isEqualTo(SOURCE_SHA);
        ScopeManifest scope = new ScopeManifest("ecommerce-annotation-fixture-v1", List.of(new ScopeRule(
                "auth-service/src/main/java", ScopeInclusion.INCLUDED, SourceRole.PRODUCTION, "NEUTRAL_PRODUCTION_ROOT")));
        IdentityService ids = new IdentityService();
        var snapshotKey = IdentityKeyBuilders.snapshot("ecommerce-annotation-fixture", "0".repeat(40), "1".repeat(64), "2".repeat(64));
        String snapshotId = ids.register(snapshotKey, "ecommerce-annotation-fixture").value();
        var unitKey = IdentityKeyBuilders.buildUnit(snapshotId, BuildSystem.MANUAL.name(), ".");
        String unitId = ids.register(unitKey, "fixture-unit").value();
        var rootKey = IdentityKeyBuilders.sourceRoot(unitId, "auth-service/src/main/java", SourceRole.PRODUCTION.name(), SourceOrigin.DECLARED_BUILD.name());
        String rootId = ids.register(rootKey, "fixture-root").value();
        var fileKey = IdentityKeyBuilders.sourceFile(rootId, SOURCE_PATH);
        SourceDocument document = SourceDocument.decode(ids.register(fileKey, SOURCE_PATH).value(), bytes, "UTF-8");
        var root = new SourceRoot(rootId, "auth-service/src/main/java", SourceRole.PRODUCTION, SourceOrigin.DECLARED_BUILD, ScopeInclusion.INCLUDED);
        var unit = new BuildUnit(unitId, ".", BuildSystem.MANUAL, 21, List.of(root),
                new ResolutionEnvironment("running-jdk-21", List.of(), List.of(), Map.of(), Completeness.COMPLETE));
        var parse = new ParseRequest(unit, document);
        var provider = new JdtFrontendProvider();
        var descriptor = provider.descriptor();
        var scientific = new ScientificConfiguration("2.1", "m2m-id-v1", scope.checksum(), AnalysisMode.FULL, "DECLARED_TARGETS", "UTF-8",
                RequirementCatalog.BASELINE_P0.stream().sorted().toList(), RequirementCatalog.P1.stream().sorted().toList(),
                List.of(), List.of(JavaAnnotationOccurrenceExtension.PROFILE_ID));
        var snapshot = new RepositorySnapshotRecord(snapshotId, snapshotKey.canonicalString(), "ecommerce-annotation-fixture",
                "0".repeat(40), "1".repeat(64), "2".repeat(64), List.of("JPR-SCOPE-001", "JPR-BUILD-001", "JPR-DET-001"));
        var environment = new SemanticEnvironmentManifest("running-jdk", "21", "ecommerce-annotation-fixture", List.of(), List.of(),
                List.of(document.contentHash()), List.of(), descriptor.implementationConfiguration().frontendArtifacts());
        var request = new AnalysisRequest(snapshotId, scientific, descriptor.implementationConfiguration(), environment);
        var context = new FrontendRunContext(new ProjectModel(List.of(unit), Set.of()), List.of(parse), request,
                Map.of("parallelism", "1", "process_isolation", "test-session"));
        try (ParserFrontendSession session = provider.open(context)) {
            ParsedUnit observed = session.withParsedUnit(parse, (parsed, resolver) -> parsed);
            var result = new Analyzer().analyzeForRunLevelAggregation(new AnalysisInput(request, snapshot, scope,
                    new ScopeResolver().resolve(SOURCE_PATH, scope, SourceOrigin.DECLARED_BUILD), unit, document,
                    SOURCE_PATH, fileKey.canonicalString(), session));
            assertThat(result).isInstanceOf(PreLocalizationAnalysisResult.Completed.class);
            var completed = (PreLocalizationAnalysisResult.Completed) result;
            var bundle = SourceRootScopeDecisions.complete(new RunLevelReferenceLocalizer().localize(
                    new RunLevelBundleAggregator().aggregate(List.of(completed.bundle()))), scope, Map.of(rootId, "APPLICATION"));
            return new Fixture(bundle, observed, document);
        }
    }

    private static ExtensionRecord extension(RepresentationBundle bundle) {
        return bundle.extensions().stream().filter(e -> e.namespace().equals(JavaAnnotationOccurrenceExtension.NAMESPACE)).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static List<OccurrenceTerminalFact> terminals(ExtensionRecord extension) {
        return (List<OccurrenceTerminalFact>) extension.payload().get("occurrence_terminals");
    }

    private static String entityId(RepresentationBundle bundle, String name) {
        return bundle.entities().stream().filter(e -> e.kind().equals("EXECUTABLE") && e.name().equals(name)).findFirst().orElseThrow().id();
    }

    private String key(OccurrenceTerminalFact t) {
        return t.family() + '|' + t.exactKind() + '|' + t.targetId() + '|' + t.ownerSuffix() + '|'
                + t.span().startUtf8Byte() + ":" + t.span().endUtf8Byte();
    }

    private static RepresentationBundle withExtensions(RepresentationBundle b, List<ExtensionRecord> extensions) {
        return new RepresentationBundle(b.analysis(), b.repositorySnapshots(), b.buildUnits(), b.sourceRoots(), b.scopeDecisions(),
                b.sourceFiles(), b.entities(), b.javaTypes(), b.executables(), b.fields(), b.annotationFacts(), b.lexicalFacts(), b.commentFacts(),
                b.invocationSites(), b.relations(), b.diagnostics(), b.coverage(), extensions);
    }

    private record Fixture(RepresentationBundle bundle, ParsedUnit unit, SourceDocument document) { }
}
