package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.AnalysisRequest;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.contract.ScientificConfiguration;
import org.mono2micro.parser.contract.SemanticEnvironmentManifest;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.frontend.jdt.JdtFrontendProvider;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.orchestration.AnalysisInput;
import org.mono2micro.parser.orchestration.Analyzer;
import org.mono2micro.parser.orchestration.PreLocalizationAnalysisResult;
import org.mono2micro.parser.project.BuildUnit;
import org.mono2micro.parser.project.Completeness;
import org.mono2micro.parser.project.ResolutionEnvironment;
import org.mono2micro.parser.project.SourceRoot;
import org.mono2micro.parser.representation.JavaAnnotationOccurrenceExtension;
import org.mono2micro.parser.representation.RepositorySnapshotRecord;
import org.mono2micro.parser.repository.BuildSystem;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.scope.ScopeResolver;
import org.mono2micro.parser.scope.ScopeRule;
import org.mono2micro.parser.scope.SourceOrigin;
import org.mono2micro.parser.scope.SourceRole;
import org.mono2micro.parser.source.SourceDocument;

class AnalysisFailureRetentionTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void nullMessageFailureRetainsOriginalThrowableAndContext(boolean aggregation) {
        RuntimeException original = new RuntimeException((String) null,
                new IllegalArgumentException("underlying failure"));
        original.addSuppressed(new IllegalStateException("cleanup failure"));
        StackTraceElement[] stack = original.getStackTrace();
        AnalysisInput input = input(original);
        String message;
        RuntimeException retained;
        if (aggregation) {
            var result = new Analyzer().analyzeForRunLevelAggregation(input);
            assertThat(result).isInstanceOf(PreLocalizationAnalysisResult.Failed.class);
            var failed = (PreLocalizationAnalysisResult.Failed) result;
            assertThat(failed.causeCode()).isEqualTo("ANALYSIS_FAILED");
            message = failed.message();
            retained = failed.cause();
        } else {
            var result = new Analyzer().analyze(input);
            assertThat(result).isInstanceOf(org.mono2micro.parser.orchestration.AnalysisResult.Failed.class);
            var failed = (org.mono2micro.parser.orchestration.AnalysisResult.Failed) result;
            assertThat(failed.causeCode()).isEqualTo("ANALYSIS_FAILED");
            message = failed.message();
            retained = failed.cause();
        }
        assertThat(message).contains("java.lang.RuntimeException", "no exception message",
                "source=" + input.repositoryRelativePath(), "build_unit=" + input.buildUnit().id());
        assertThat(retained).isSameAs(original);
        assertThat(retained.getStackTrace()).containsExactly(stack);
        assertThat(retained.getCause()).isSameAs(original.getCause());
        var trace = new java.io.StringWriter();
        retained.printStackTrace(new java.io.PrintWriter(trace));
        assertThat(trace.toString()).contains("AnalysisFailureRetentionTest", "Caused by:",
                "underlying failure", "Suppressed:", "cleanup failure");
    }

    private AnalysisInput input(RuntimeException failure) {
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
                "class Sample {}".getBytes(StandardCharsets.UTF_8), "UTF-8");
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

        var frontend = new org.mono2micro.parser.frontend.ParserFrontend() {
            public org.mono2micro.parser.frontend.FrontendDescriptor descriptor() { return descriptor; }
            public <T> T withParsedUnit(ParseRequest parsed,
                    org.mono2micro.parser.frontend.ParsedUnitAction<T> action) { throw failure; }
        };
        return new AnalysisInput(request, snapshot, scope,
                new ScopeResolver().resolve(path, scope, SourceOrigin.DECLARED_BUILD),
                unit, document, path, fileKey.canonicalString(), frontend);
    }
}
