package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.AnalysisRequest;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.contract.ScientificConfiguration;
import org.mono2micro.parser.contract.SemanticEnvironmentManifest;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.frontend.ParserFrontendSession;
import org.mono2micro.parser.frontend.jdt.JdtFrontendProvider;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.orchestration.AnalysisInput;
import org.mono2micro.parser.orchestration.Analyzer;
import org.mono2micro.parser.orchestration.PreLocalizationAnalysisResult;
import org.mono2micro.parser.orchestration.RunLevelBundleAggregator;
import org.mono2micro.parser.orchestration.RunLevelReferenceLocalizer;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.project.Completeness;
import org.mono2micro.parser.project.ProjectModel;
import org.mono2micro.parser.project.ResolutionEnvironment;
import org.mono2micro.parser.project.SourceRoot;
import org.mono2micro.parser.representation.JavaAnnotationOccurrenceExtension;
import org.mono2micro.parser.representation.ExtensionRecord;
import org.mono2micro.parser.representation.RepositorySnapshotRecord;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.scope.ScopeResolver;
import org.mono2micro.parser.scope.ScopeRule;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.source.SourceDocument;
import org.mono2micro.parser.validation.JsonSemanticInvariantValidator;
import org.mono2micro.parser.validation.SemanticInvariantValidator;

class SourceArrayResolutionIntegrationTest {
    private static final String SOURCE = "package neutral; class Item {} class Sample { Item[] items; Item[][] grid; }";

    @Test void arrayElementTargetsRemainCoherentBeforeAndAfterLocalization() throws Exception {
        String path = "src/main/java/neutral/Sample.java";
        ScopeManifest scope = new ScopeManifest("annotation-occurrence-scope-v1", List.of(
                new ScopeRule("src/main/java", ScopeInclusion.INCLUDED,
                        SourceRole.PRODUCTION, "NEUTRAL_PRODUCTION_ROOT")));
        IdentityService identities = new IdentityService();
        var snapshotKey = IdentityKeyBuilders.snapshot("neutral", "0".repeat(40),
                "1".repeat(64), "2".repeat(64));
        String snapshotId = identities.register(snapshotKey, "neutral-snapshot").value();
        var unitKey = IdentityKeyBuilders.buildUnit(snapshotId, BuildSystem.MANUAL.name(), ".");
        String unitId = identities.register(unitKey, "neutral-unit").value();
        var rootKey = IdentityKeyBuilders.sourceRoot(unitId, "src/main/java",
                SourceRole.PRODUCTION.name(), SourceOrigin.DECLARED_BUILD.name());
        String rootId = identities.register(rootKey, "neutral-root").value();
        var fileKey = IdentityKeyBuilders.sourceFile(rootId, path);
        String fileId = identities.register(fileKey, path).value();
        SourceDocument document = SourceDocument.decode(fileId,
                SOURCE.getBytes(StandardCharsets.UTF_8), "UTF-8");
        SourceRoot root = new SourceRoot(rootId, "src/main/java", SourceRole.PRODUCTION,
                SourceOrigin.DECLARED_BUILD, ScopeInclusion.INCLUDED);
        BuildUnit unit = new BuildUnit(unitId, ".", BuildSystem.MANUAL, 21, List.of(root),
                new ResolutionEnvironment("running-jdk-21", List.of(), List.of(), Map.of(),
                        Completeness.COMPLETE));
        ParseRequest parseRequest = new ParseRequest(unit, document);
        JdtFrontendProvider provider = new JdtFrontendProvider();
        var descriptor = provider.descriptor();
        ScientificConfiguration scientific = new ScientificConfiguration(
                "2.1", "m2m-id-v1", scope.checksum(), AnalysisMode.FULL,
                "DECLARED_TARGETS", "UTF-8",
                RequirementCatalog.BASELINE_P0.stream().sorted().toList(),
                RequirementCatalog.P1.stream().sorted().toList(), List.of(),
                List.of(JavaAnnotationOccurrenceExtension.PROFILE_ID));
        RepositorySnapshotRecord snapshot = new RepositorySnapshotRecord(snapshotId,
                snapshotKey.canonicalString(), "neutral", "0".repeat(40), "1".repeat(64),
                "2".repeat(64), List.of("JPR-SCOPE-001", "JPR-BUILD-001", "JPR-DET-001"));
        SemanticEnvironmentManifest environment = new SemanticEnvironmentManifest(
                "running-jdk", "21", "neutral", List.of(), List.of(),
                List.of(document.contentHash()), List.of(),
                descriptor.implementationConfiguration().frontendArtifacts());
        AnalysisRequest request = new AnalysisRequest(snapshot.id(), scientific,
                descriptor.implementationConfiguration(), environment);
        FrontendRunContext context = new FrontendRunContext(
                new ProjectModel(List.of(unit), java.util.Set.of()), List.of(parseRequest), request,
                Map.of("parallelism", "1", "process_isolation", "test-session"));

        try (ParserFrontendSession session = provider.open(context)) {
            PreLocalizationAnalysisResult result = new Analyzer().analyzeForRunLevelAggregation(new AnalysisInput(
                    request, snapshot, scope,
                    new ScopeResolver().resolve(path, scope, SourceOrigin.DECLARED_BUILD),
                    unit, document, path, fileKey.canonicalString(), session));
            assertThat(result).isInstanceOf(PreLocalizationAnalysisResult.Completed.class);
            var completed = (PreLocalizationAnalysisResult.Completed) result;
            var bundle = org.mono2micro.parser.orchestration.SourceRootScopeDecisions.complete(
                    new RunLevelReferenceLocalizer().localize(
                            new RunLevelBundleAggregator().aggregate(List.of(completed.bundle()))), scope,
                    Map.of(rootId, "APPLICATION"));
            assertThat(bundle.fields()).hasSize(2);
            var bytes = new BundleSerializer().serialize(bundle).bytes();
            var json = new ObjectMapper().readTree(bytes);
            assertThat(new SemanticInvariantValidator().validate(bundle).errors()).isEmpty();
            assertThat(new JsonSemanticInvariantValidator().validate(json).errors()).isEmpty();
            for (var field : json.path("fields")) {
                assertThat(field.path("declared_type").path("status").asText()).isEqualTo("RESOLVED_LOCAL");
                assertThat(field.path("declared_type").path("descriptor").asText()).isEqualTo("neutral.Item");
                assertThat(field.path("declared_type_syntax").asText()).isIn("Item[]", "Item[][]");
            }
            var changed = json.deepCopy();
            ((com.fasterxml.jackson.databind.node.ObjectNode) changed.path("fields").get(0).path("declared_type"))
                    .put("descriptor", "neutral.Item[]");
            assertThat(new JsonSemanticInvariantValidator().validate(changed).errors()).isNotEmpty();
        }
    }
}
