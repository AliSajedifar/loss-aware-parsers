package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.AnalysisRequest;
import org.mono2micro.parser.contract.RequirementCatalog;
import org.mono2micro.parser.contract.ScientificConfiguration;
import org.mono2micro.parser.contract.SemanticEnvironmentManifest;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.ParseRequest;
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
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension;
import org.mono2micro.parser.representation.JavaTypeRecord;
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

class JavaTypeModifierProjectionIntegrationTest {
    private static final String SOURCE = """
            package neutral;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;
            @Retention(RetentionPolicy.RUNTIME)
            @interface Braced { String[] value(); }
            /** Public abstraction. {@link java.util.Map} */
            public abstract class Types {
                int field;
                static final class Nested { }
                Object anonymous() { return new Object() { }; }
                void run() {
                    class Local { }
                }
            }
            final class FinalWithField { int field; }
            @Braced({"{", "}"})
            final class FinalWithAnnotation { }
            class PackagePrivate { }
            interface Face { }
            @interface Marker { }
            enum Choice { ONE }
            record Data(String value) { }
            """;

    @Test void baseTypesUseTheSameEffectiveModifierAuthorityAsExactlyOneTypeDetail()
            throws Exception {
        PreLocalizationAnalysisResult result = analyze();
        assertThat(result).isInstanceOf(PreLocalizationAnalysisResult.Completed.class);
        var completed = (PreLocalizationAnalysisResult.Completed) result;
        var provisional = new RunLevelReferenceLocalizer().localize(
                new RunLevelBundleAggregator().aggregate(List.of(completed.bundle())));
        var bundle = org.mono2micro.parser.orchestration.SourceRootScopeDecisions.complete(provisional, declaredScope(),
                provisional.sourceRoots().stream().collect(java.util.stream.Collectors.toMap(
                        org.mono2micro.parser.representation.SourceRootRecord::id, root -> "APPLICATION")));
        var extension = bundle.extensions().stream().filter(value ->
                "org.mono2micro.java.staticsemantics".equals(value.namespace()))
                .findFirst().orElseThrow();
        @SuppressWarnings("unchecked")
        List<JavaStaticSemanticsExtension.DeclarationFact> declarations =
                (List<JavaStaticSemanticsExtension.DeclarationFact>)
                        extension.payload().get("declarations");
        List<JavaStaticSemanticsExtension.DeclarationFact> details = declarations.stream()
                .filter(value -> "TYPE_DETAIL".equals(value.kind())).toList();
        Map<String, JavaStaticSemanticsExtension.DeclarationFact> detailByType = details.stream()
                .collect(Collectors.toMap(
                        JavaStaticSemanticsExtension.DeclarationFact::baseEntityId,
                        Function.identity()));

        assertThat(details).hasSameSizeAs(bundle.javaTypes());
        assertThat(detailByType).hasSameSizeAs(bundle.javaTypes());
        assertThat(bundle.javaTypes()).allSatisfy(type -> {
            var detail = detailByType.get(type.entityId());
            assertThat(detail).isNotNull();
            assertThat(normalized(type.modifiers())).isEqualTo(normalized(detail.modifiers()));
            if (!detail.implicit())
                assertThat(bundle.sourceFiles().get(0).canonicalUtf8Text())
                        .contains(detail.exactSourceSlice());
        });
        Map<String, JavaTypeRecord> byName = details.stream().collect(Collectors.toMap(
                JavaStaticSemanticsExtension.DeclarationFact::name,
                value -> bundle.javaTypes().stream().filter(type ->
                        type.entityId().equals(value.baseEntityId())).findFirst().orElseThrow(),
                (left, right) -> left));
        assertThat(normalized(byName.get("Types").modifiers())).contains("PUBLIC", "ABSTRACT");
        assertThat(normalized(byName.get("FinalWithField").modifiers())).contains("FINAL");
        assertThat(normalized(byName.get("FinalWithAnnotation").modifiers())).contains("FINAL");
        assertThat(normalized(byName.get("Nested").modifiers())).contains("STATIC", "FINAL");
        assertThat(normalized(byName.get("PackagePrivate").modifiers()))
                .doesNotContain("PUBLIC", "PROTECTED", "PRIVATE");
        assertThat(details).extracting(JavaStaticSemanticsExtension.DeclarationFact::name)
                .contains("Face", "Marker", "Choice", "Data", "Local");
        assertThat(bundle.javaTypes()).extracting(JavaTypeRecord::nestingKind)
                .contains("LOCAL", "ANONYMOUS");
        assertThat(new SemanticInvariantValidator().validate(bundle).errors()).isEmpty();
        byte[] canonicalBytes = new BundleSerializer().serialize(bundle).bytes();
        assertThat(new JsonSemanticInvariantValidator().validate(
                new ObjectMapper().readTree(canonicalBytes)).errors()).isEmpty();

        JavaTypeRecord first = bundle.javaTypes().get(0);
        var changedTypes = new ArrayList<>(bundle.javaTypes());
        changedTypes.set(0, new JavaTypeRecord(first.entityId(), first.declarationKind(),
                first.nestingKind(), first.enclosingTypeId(), first.enclosingExecutableId(),
                List.of("volatile"), first.requirementRefs()));
        assertThat(new SemanticInvariantValidator().validate(copy(bundle, changedTypes)).errors())
                .anyMatch(error -> error.contains("Java type/TYPE_DETAIL modifier mismatch"));

        ObjectNode jsonMutation = (ObjectNode) new ObjectMapper()
                .readTree(canonicalBytes);
        ArrayNode modifiers = (ArrayNode) jsonMutation.path("java_types").path(0).path("modifiers");
        modifiers.removeAll().add("volatile");
        assertThat(new JsonSemanticInvariantValidator().validate(jsonMutation).errors())
                .anyMatch(error -> error.contains("Java type/TYPE_DETAIL modifier mismatch"));
    }

    private RepresentationBundle copy(RepresentationBundle source, List<JavaTypeRecord> types) {
        return new RepresentationBundle(source.analysis(), source.repositorySnapshots(),
                source.buildUnits(), source.sourceRoots(), source.scopeDecisions(), source.sourceFiles(),
                source.entities(), types, source.executables(), source.fields(), source.annotationFacts(),
                source.lexicalFacts(), source.commentFacts(), source.invocationSites(), source.relations(),
                source.diagnostics(), source.coverage(), source.extensions());
    }

    private List<String> normalized(List<String> values) {
        return values.stream().map(value -> value.toUpperCase(Locale.ROOT)).sorted().toList();
    }

    private static ScopeManifest declaredScope() {
        return new ScopeManifest("type-modifier-scope-v1", List.of(
                new ScopeRule("src/main/java", ScopeInclusion.INCLUDED,
                        SourceRole.PRODUCTION, "NEUTRAL_PRODUCTION_ROOT")));
    }

    private PreLocalizationAnalysisResult analyze() {
        String path = "src/main/java/neutral/Types.java";
        ScopeManifest scope = declaredScope();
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
                List.of(JavaStaticSemanticsExtension.PROFILE_ID));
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
        try (var session = provider.open(context)) {
            return new Analyzer().analyzeForRunLevelAggregation(new AnalysisInput(request, snapshot, scope,
                    new ScopeResolver().resolve(path, scope, SourceOrigin.DECLARED_BUILD),
                    unit, document, path, fileKey.canonicalString(), session));
        }
    }
}
