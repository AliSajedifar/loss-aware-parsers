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

class JavaAnnotationOccurrenceExtensionIntegrationTest {
    private static final String SOURCE = """
            package neutral;
            import java.lang.annotation.*;
            @Target({ElementType.PARAMETER, ElementType.LOCAL_VARIABLE})
            @interface Mark { String value() default "default-value"; }
            class Sample {
                void run(@Mark("parameter") int count) {
                    @Mark("local") String value = "x";
                }
            }
            """;

    @Test void analyzerPublishesValidatedTypedAndJsonOccurrenceExtension() throws Exception {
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
            var extension = bundle.extensions().stream().filter(value ->
                    JavaAnnotationOccurrenceExtension.NAMESPACE.equals(value.namespace()))
                    .findFirst().orElseThrow();
            assertThat((List<?>) extension.payload().get("application_values")).hasSize(2);
            assertThat((List<?>) extension.payload().get("default_values")).hasSize(1);
            assertThat((List<?>) extension.payload().get("occurrence_terminals")).hasSize(10);
            var assurance = (JavaAnnotationOccurrenceExtension.AssuranceSummary)
                    extension.payload().get("assurance");
            assertThat(assurance.terminalOccurrences()).isGreaterThan(
                    ((List<?>) extension.payload().get("occurrence_terminals")).size());
            assertThat(new SemanticInvariantValidator().validate(bundle).errors()).isEmpty();
            assertThat(new JsonSemanticInvariantValidator().validate(
                     new ObjectMapper().readTree(new BundleSerializer().serialize(bundle).bytes()))
                     .errors()).isEmpty();

            RepresentationBundle missingApplication = withoutFirstOccurrenceValue(
                    bundle, extension, "application_values");
            assertThat(new SemanticInvariantValidator().validate(missingApplication).errors())
                    .anyMatch(error -> error.contains(
                            "Static annotation target must have exactly one occurrence application"));
            RepresentationBundle missingTerminal = withoutFirstOccurrenceValue(
                    bundle, extension, "occurrence_terminals");
            assertThat(new SemanticInvariantValidator().validate(missingTerminal).errors())
                    .anyMatch(error -> error.contains(
                            "Annotation occurrence terminal projection does not close"));

            var validJson = new ObjectMapper().readTree(new BundleSerializer().serialize(bundle).bytes());
            var missingApplicationJson = validJson.deepCopy();
            occurrencePayload(missingApplicationJson).withArray("application_values").remove(0);
            assertThat(new JsonSemanticInvariantValidator().validate(missingApplicationJson).errors())
                    .anyMatch(error -> error.contains(
                            "Static annotation target must have exactly one occurrence application"));
            var missingTerminalJson = validJson.deepCopy();
            occurrencePayload(missingTerminalJson).withArray("occurrence_terminals").remove(0);
            assertThat(new JsonSemanticInvariantValidator().validate(missingTerminalJson).errors())
                    .anyMatch(error -> error.contains(
                            "Annotation occurrence terminal projection does not close"));
        }
    }

    private RepresentationBundle withoutFirstOccurrenceValue(
            RepresentationBundle bundle, ExtensionRecord occurrence, String family) {
        Map<String, Object> payload = new java.util.TreeMap<>(occurrence.payload());
        List<?> values = (List<?>) payload.get(family);
        payload.put(family, List.copyOf(values.subList(1, values.size())));
        ExtensionRecord replacement = new ExtensionRecord(
                occurrence.id(), occurrence.namespace(), occurrence.version(), occurrence.profileId(),
                occurrence.requiredSemantics(), occurrence.subjects(), occurrence.provenance(),
                occurrence.requirementRefs(), payload);
        List<ExtensionRecord> extensions = bundle.extensions().stream()
                .map(value -> value == occurrence ? replacement : value).toList();
        return new RepresentationBundle(bundle.analysis(), bundle.repositorySnapshots(), bundle.buildUnits(),
                bundle.sourceRoots(), bundle.scopeDecisions(), bundle.sourceFiles(), bundle.entities(),
                bundle.javaTypes(), bundle.executables(), bundle.fields(), bundle.annotationFacts(),
                bundle.lexicalFacts(), bundle.commentFacts(), bundle.invocationSites(), bundle.relations(),
                bundle.diagnostics(), bundle.coverage(), extensions);
    }

    private com.fasterxml.jackson.databind.node.ObjectNode occurrencePayload(
            com.fasterxml.jackson.databind.JsonNode bundle) {
        for (var extension : bundle.path("extensions")) {
            if (JavaAnnotationOccurrenceExtension.NAMESPACE.equals(
                    extension.path("namespace").asText()))
                return (com.fasterxml.jackson.databind.node.ObjectNode) extension.path("payload");
        }
        throw new IllegalArgumentException("Annotation-occurrence extension is absent");
    }
}
