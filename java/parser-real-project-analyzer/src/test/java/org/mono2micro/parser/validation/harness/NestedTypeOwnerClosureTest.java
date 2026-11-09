package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.AnalysisRequest;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.contract.ScientificConfiguration;
import org.mono2micro.parser.contract.SemanticEnvironmentManifest;
import org.mono2micro.parser.frontend.FrontendDescriptor;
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
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.representation.RepositorySnapshotRecord;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.schema.SchemaRegistry;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.scope.ScopeResolver;
import org.mono2micro.parser.scope.ScopeRule;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.source.SourceDocument;
import org.mono2micro.parser.validation.JsonSemanticInvariantValidator;
import org.mono2micro.parser.validation.SchemaValidator;
import org.mono2micro.parser.validation.SemanticInvariantValidator;

/**
 * Java allows a local or anonymous type in a class-body initializer and in a field initializer,
 * where no enclosing method or constructor exists. This closes that shape end to end: the frontend
 * must attach such a type to a declaration Schema 2.1 can name, and both validators must accept the
 * resulting bundle while still requiring exactly one enclosing owner that equals the entity owner.
 */
class NestedTypeOwnerClosureTest {
    private static final String SOURCE = """
            package neutral;

            class Holder {
                static Runnable staticField = new Runnable() { public void run() { } };
                Runnable instanceField = new Runnable() { public void run() { } };

                static {
                    Runnable inStaticInitializer = new Runnable() { public void run() { } };
                    class Clash { }
                    inStaticInitializer.run();
                    new Clash();
                }

                {
                    Runnable inInstanceInitializer = new Runnable() { public void run() { } };
                    inInstanceInitializer.run();
                }

                void method() {
                    Runnable inMethod = new Runnable() { public void run() { } };
                    class Clash { }
                    inMethod.run();
                    new Clash();
                }
            }
            """;

    @Test void typesDeclaredOutsideExecutablesCloseValidationAgainstTheirDeclaringType() throws Exception {
        RepresentationBundle bundle = analyze();

        assertThat(new SemanticInvariantValidator().validate(bundle).errors()).isEmpty();
        var serialized = new BundleSerializer().serialize(bundle);
        JsonNode canonical = new BundleSerializer().readValidated(serialized.bytes());
        assertThat(new SchemaValidator(new SchemaRegistry()).validate(canonical).errors()).isEmpty();
        assertThat(new JsonSemanticInvariantValidator().validate(canonical).errors()).isEmpty();
        assertThat(bundle.coverage().conserved()).isTrue();
        assertThat(bundle.coverage().silentLossCount()).isZero();

        Map<String, JsonNode> entities = new java.util.HashMap<>();
        canonical.path("entities").forEach(entity -> entities.put(entity.path("id").asText(), entity));
        List<JsonNode> anonymous = new ArrayList<>();
        List<JsonNode> local = new ArrayList<>();
        for (JsonNode type : canonical.path("java_types")) {
            if ("ANONYMOUS".equals(type.path("nesting_kind").asText())) anonymous.add(type);
            if ("LOCAL".equals(type.path("nesting_kind").asText())) local.add(type);
        }

        assertThat(anonymous).hasSize(5);
        assertThat(local).hasSize(2);
        for (JsonNode type : anonymous) {
            assertEnclosingOwnerIsExactlyOneAndMatchesEntity(type, entities);
        }
        for (JsonNode type : local) {
            assertEnclosingOwnerIsExactlyOneAndMatchesEntity(type, entities);
        }

        // Two field initializers and two class-body initializers hold anonymous types with no
        // enclosing executable; one anonymous type and one local type sit inside the method body.
        assertThat(anonymous.stream().filter(type -> type.has("enclosing_type_id")).count()).isEqualTo(4);
        assertThat(anonymous.stream().filter(type -> type.has("enclosing_executable_id")).count()).isEqualTo(1);
        assertThat(local.stream().filter(type -> type.has("enclosing_type_id")).count()).isEqualTo(1);
        assertThat(local.stream().filter(type -> type.has("enclosing_executable_id")).count()).isEqualTo(1);
    }

    private void assertEnclosingOwnerIsExactlyOneAndMatchesEntity(JsonNode type,
                                                                  Map<String, JsonNode> entities) {
        boolean executable = type.has("enclosing_executable_id");
        boolean enclosingType = type.has("enclosing_type_id");
        assertThat(executable).isNotEqualTo(enclosingType);
        String enclosing = executable ? type.path("enclosing_executable_id").asText()
                : type.path("enclosing_type_id").asText();
        JsonNode entity = entities.get(type.path("entity_id").asText());
        assertThat(entity).isNotNull();
        assertThat(entity.path("owner_id").asText()).isEqualTo(enclosing);
        JsonNode owner = entities.get(enclosing);
        assertThat(owner).isNotNull();
        assertThat(owner.path("kind").asText()).isEqualTo(executable ? "EXECUTABLE" : "TYPE");
    }

    private RepresentationBundle analyze() throws Exception {
        String path = "src/main/java/neutral/Holder.java";
        List<ScopeRule> rules = List.of(new ScopeRule("src/main/java", ScopeInclusion.INCLUDED,
                SourceRole.PRODUCTION, "NEUTRAL_PRODUCTION_ROOT"));
        ScopeManifest scope = new ScopeManifest("neutral-nested-type-scope-v1", rules);
        IdentityService identities = new IdentityService();
        var snapshotKey = IdentityKeyBuilders.snapshot("neutral", "0".repeat(40), "1".repeat(64),
                "2".repeat(64));
        String snapshotId = identities.register(snapshotKey, snapshotKey.canonicalString()).value();
        var unitKey = IdentityKeyBuilders.buildUnit(snapshotId, BuildSystem.MANUAL.name(), ".");
        String unitId = identities.register(unitKey, "neutral:.").value();
        var rootKey = IdentityKeyBuilders.sourceRoot(unitId, "src/main/java",
                SourceRole.PRODUCTION.name(), SourceOrigin.DECLARED_BUILD.name());
        String rootId = identities.register(rootKey, "neutral:src/main/java").value();
        var sourceKey = IdentityKeyBuilders.sourceFile(rootId, path);
        String sourceId = identities.register(sourceKey, path).value();
        SourceRoot root = new SourceRoot(rootId, "src/main/java", SourceRole.PRODUCTION,
                SourceOrigin.DECLARED_BUILD, ScopeInclusion.INCLUDED);
        BuildUnit unit = new BuildUnit(unitId, ".", BuildSystem.MANUAL, 21, List.of(root),
                new ResolutionEnvironment("running-jdk-21", List.of(), List.of(), Map.of(),
                        Completeness.COMPLETE));
        SourceDocument document = SourceDocument.decode(sourceId,
                SOURCE.getBytes(StandardCharsets.UTF_8), "UTF-8");
        ParseRequest request = new ParseRequest(unit, document);

        JdtFrontendProvider provider = new JdtFrontendProvider();
        FrontendDescriptor descriptor = provider.descriptor();
        ScientificConfiguration scientific = new ScientificConfiguration("2.1", "m2m-id-v1",
                scope.checksum(), AnalysisMode.FULL, "DECLARED_TARGETS", "UTF-8",
                RequirementCatalog.BASELINE_P0.stream().sorted().toList(),
                RequirementCatalog.P1.stream().sorted().toList(), List.of(), List.of("P1"));
        RepositorySnapshotRecord snapshot = new RepositorySnapshotRecord(snapshotId,
                snapshotKey.canonicalString(), "neutral", "0".repeat(40), "1".repeat(64), "2".repeat(64),
                List.of("JPR-SCOPE-001", "JPR-BUILD-001", "JPR-DET-001"));
        SemanticEnvironmentManifest environment = new SemanticEnvironmentManifest("running-jdk", "21",
                "neutral", List.of(), List.of(), List.of(document.contentHash()), List.of(),
                descriptor.implementationConfiguration().frontendArtifacts());
        AnalysisRequest analysisRequest = new AnalysisRequest(snapshot.id(), scientific,
                descriptor.implementationConfiguration(), environment);
        FrontendRunContext context = new FrontendRunContext(new ProjectModel(List.of(unit), java.util.Set.of()),
                List.of(request), analysisRequest,
                Map.of("parallelism", "1", "process_isolation", "test-session"));

        try (ParserFrontendSession session = provider.open(context)) {
            AnalysisInput input = new AnalysisInput(analysisRequest, snapshot, scope,
                    new ScopeResolver().resolve(path, scope, SourceOrigin.DECLARED_BUILD), unit, document,
                    path, sourceKey.canonicalString(), session);
            PreLocalizationAnalysisResult result =
                    new Analyzer().analyzeForRunLevelAggregation(input);
            assertThat(result).isInstanceOf(PreLocalizationAnalysisResult.Completed.class);
            return org.mono2micro.parser.orchestration.SourceRootScopeDecisions.complete(
                    new RunLevelReferenceLocalizer().localize(new RunLevelBundleAggregator().aggregate(
                            List.of(((PreLocalizationAnalysisResult.Completed) result).bundle()))), scope,
                    Map.of(rootId, "APPLICATION"));
        }
    }
}
