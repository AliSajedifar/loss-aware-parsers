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

class PivotalFieldInitializerOwnerIntegrationTest {
    private static final String SOURCE_SHA = "12ae06cd28ae60a877bca034c0f9e2569dcc77bd406af4caae87590f454074a0";
    private static final String SOURCE_PATH = "zipkin-server/src/main/java/zipkin2/server/internal/ZipkinHttpCollector.java";

    @Test void exactThreeSurviveAssemblyTypedJsonSchemaAndFileReadbackWithDiagnosticClosure() throws Exception {
        var fixture = analyze();
        var bundle = fixture.bundle();
        var extension = bundle.extensions().stream().filter(e -> JavaStaticSemanticsExtension.SCHEMA_VERSION.equals(
                e.payload().get("schema_version"))).findFirst().orElseThrow();
        @SuppressWarnings("unchecked") var declarations = (List<JavaStaticSemanticsExtension.DeclarationFact>) extension.payload().get("declarations");
        @SuppressWarnings("unchecked") var relations = (List<JavaStaticSemanticsExtension.StructuralRelationFact>) extension.payload().get("structural_relations");
        var initializer = declarations.stream().filter(d -> d.kind().equals("INITIALIZER")
                && d.declarationSpan().startUtf8Byte() == 6048 && d.declarationSpan().endUtf8Byte() == 6191).findFirst().orElseThrow();
        var exact = relations.stream().filter(r -> r.kind().equals("GENERAL_TYPE_REFERENCE") && Set.of("6052:6063", "6064:6068", "6064:6070")
                .contains(r.span().startUtf8Byte() + ":" + r.span().endUtf8Byte())).toList();
        assertThat(exact).hasSize(3);
        assertThat(exact).extracting(JavaStaticSemanticsExtension.StructuralRelationFact::exactSourceSlice).containsExactlyInAnyOrder("ThreadLocal", "byte", "byte[]");
        exact.forEach(r -> {
            assertThat(r.sourceDeclarationId()).isEqualTo(initializer.id());
            assertThat(fixture.document().slice(r.span())).isEqualTo(r.exactSourceSlice()).isEqualTo(r.requestedTarget());
            assertThat(r.resolutionStatus()).isIn("RESOLVED_EXTERNAL", "UNRESOLVED", "RECOVERED_PARTIAL");
            if (r.resolutionStatus().equals("RESOLVED_EXTERNAL")) assertThat(r.terminal()).isEqualTo("EXTERNAL_TERMINAL");
            else {
                assertThat(r.terminal()).isEqualTo("UNRESOLVED_TERMINAL");
                assertThat(r.diagnosticIds()).isNotEmpty();
            }
            r.diagnosticIds().forEach(id -> assertThat(bundle.diagnostics()).anyMatch(d -> d.diagnosticId().equals(id)));
        });
        assertThat(bundle.coverage().observedCandidates()).isEqualTo(bundle.coverage().terminalCandidates());
        assertThat(bundle.coverage().silentLossCount()).isZero();
        assertThat(new SemanticInvariantValidator().validate(bundle).errors()).isEmpty();
        var serializer = new BundleSerializer();
        byte[] serialized = serializer.serialize(bundle).bytes();
        JsonNode json = serializer.readValidated(serialized);
        assertThat(new JsonSemanticInvariantValidator().validate(json).errors()).isEmpty();
        Path output = Path.of("target/pivotal-field-initializer-owner.json");
        Files.write(output, serialized);
        JsonNode readback = serializer.readValidatedFile(output).document();
        assertThat(readback).isEqualTo(json);
        JsonNode payload = java.util.stream.StreamSupport.stream(readback.path("extensions").spliterator(), false)
                .map(e -> e.path("payload")).filter(p -> p.path("schema_version").asText().equals(JavaStaticSemanticsExtension.SCHEMA_VERSION)).findFirst().orElseThrow();
        var jsonExact = java.util.stream.StreamSupport.stream(payload.path("structural_relations").spliterator(), false)
                .filter(r -> exact.stream().anyMatch(e -> e.id().equals(r.path("id").asText()))).toList();
        assertThat(jsonExact).hasSize(3).allSatisfy(r -> assertThat(r.path("source_declaration_id").asText()).isEqualTo(initializer.id()));
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(Path.of("target/pivotal-owner-regression-accounting.json").toFile(), Map.of(
                "source_sha256", SOURCE_SHA, "owner", initializer, "exact_relations", exact,
                "observed", bundle.coverage().observedCandidates(), "terminal", bundle.coverage().terminalCandidates(), "silent_loss", bundle.coverage().silentLossCount(),
                "typed_json_schema_readback", "PASS"));
    }

    @Test void repeatedExactInputHasStableRelationIdsOwnersAndSemanticKeys() throws Exception {
        var first = analyze().bundle();
        var second = analyze().bundle();
        var firstPayload = first.extensions().stream().filter(e -> JavaStaticSemanticsExtension.SCHEMA_VERSION.equals(e.payload().get("schema_version")))
                .findFirst().orElseThrow().payload();
        var secondPayload = second.extensions().stream().filter(e -> JavaStaticSemanticsExtension.SCHEMA_VERSION.equals(e.payload().get("schema_version")))
                .findFirst().orElseThrow().payload();
        assertThat(firstPayload.get("structural_relations")).isEqualTo(secondPayload.get("structural_relations"));
        assertThat(firstPayload.get("declarations")).isEqualTo(secondPayload.get("declarations"));
        assertThat(firstPayload.get("native_candidate_universe")).isEqualTo(secondPayload.get("native_candidate_universe"));
    }

    private Fixture analyze() throws Exception {
        Path rootPath = Path.of("").toAbsolutePath();
        while (!Files.isDirectory(rootPath.resolve("fixtures/pivotal-field-initializer-owner"))) rootPath = rootPath.getParent();
        byte[] bytes = Files.readAllBytes(rootPath.resolve("fixtures/pivotal-field-initializer-owner/ZipkinHttpCollector.java.txt"));
        assertThat(bytes).hasSize(6630);
        assertThat(Hashing.sha256Hex(bytes)).isEqualTo(SOURCE_SHA);
        ScopeManifest scope = new ScopeManifest("pivotal-owner-fixture-v1", List.of(new ScopeRule(
                "zipkin-server/src/main/java", ScopeInclusion.INCLUDED, SourceRole.PRODUCTION, "NEUTRAL_PRODUCTION_ROOT")));
        IdentityService ids = new IdentityService();
        var snapshotKey = IdentityKeyBuilders.snapshot("pivotal-owner-fixture", "0".repeat(40), "1".repeat(64), "2".repeat(64));
        String snapshotId = ids.register(snapshotKey, "pivotal-owner-fixture").value();
        var unitKey = IdentityKeyBuilders.buildUnit(snapshotId, BuildSystem.MANUAL.name(), ".");
        String unitId = ids.register(unitKey, "fixture-unit").value();
        var rootKey = IdentityKeyBuilders.sourceRoot(unitId, "zipkin-server/src/main/java", SourceRole.PRODUCTION.name(), SourceOrigin.DECLARED_BUILD.name());
        String rootId = ids.register(rootKey, "fixture-root").value();
        var fileKey = IdentityKeyBuilders.sourceFile(rootId, SOURCE_PATH);
        SourceDocument document = SourceDocument.decode(ids.register(fileKey, SOURCE_PATH).value(), bytes, "UTF-8");
        var root = new SourceRoot(rootId, "zipkin-server/src/main/java", SourceRole.PRODUCTION, SourceOrigin.DECLARED_BUILD, ScopeInclusion.INCLUDED);
        var unit = new BuildUnit(unitId, ".", BuildSystem.MANUAL, 21, List.of(root),
                new ResolutionEnvironment("running-jdk-21", List.of(), List.of(), Map.of(), Completeness.COMPLETE));
        var parse = new ParseRequest(unit, document);
        var provider = new JdtFrontendProvider();
        var descriptor = provider.descriptor();
        var scientific = new ScientificConfiguration("2.1", "m2m-id-v1", scope.checksum(), AnalysisMode.FULL, "DECLARED_TARGETS", "UTF-8",
                RequirementCatalog.BASELINE_P0.stream().sorted().toList(), RequirementCatalog.P1.stream().sorted().toList(),
                List.of(), List.of(JavaStaticSemanticsExtension.PROFILE_ID));
        var snapshot = new RepositorySnapshotRecord(snapshotId, snapshotKey.canonicalString(), "pivotal-owner-fixture",
                "0".repeat(40), "1".repeat(64), "2".repeat(64), List.of("JPR-SCOPE-001", "JPR-BUILD-001", "JPR-DET-001"));
        var environment = new SemanticEnvironmentManifest("running-jdk", "21", "pivotal-owner-fixture", List.of(), List.of(),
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

    private record Fixture(RepresentationBundle bundle, ParsedUnit unit, SourceDocument document) { }
}
