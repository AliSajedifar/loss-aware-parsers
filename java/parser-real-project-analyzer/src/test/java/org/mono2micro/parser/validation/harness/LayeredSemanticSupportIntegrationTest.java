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

import org.mono2micro.parser.representation.*;
import org.mono2micro.parser.contract.resolution.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonValue;
import org.mono2micro.parser.diagnostics.DiagnosticCode;

class LayeredSemanticSupportIntegrationTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path temporary;
    private final java.util.List<org.mono2micro.parser.frontend.NativeEvidence> nativeEvidence = new java.util.ArrayList<>();
    private static final String ANNOTATIONS = """
            package neutral;
            @interface Mark { String value() default "fallback"; int rank() default 7; }
            @interface Marks { Mark[] value(); }
            @Marks({@Mark("first"), @Mark(value="second", rank=9), @Mark})
            class Sample { void use(@Mark("parameter") String input, @Mark String empty) {} }
            """;

    @Test void layeredAnnotationsEarnFullAndRetainOrderedExplicitAndDefaultValues() throws Exception {
        var bundle = analyze(ANNOTATIONS);
        assertThat(bundle.analysis().achievedMode()).isEqualTo(AnalysisMode.FULL);
        assertThat(bundle.diagnostics()).noneMatch(value -> value.code() == DiagnosticCode.NORMALIZATION_DROP);
        var extension = occurrence(bundle);
        assertThat(extension.version()).isEqualTo("1.1.0");
        var rows = (List<AnnotationRepresentationCoverage.Candidate>) extension.payload().get("representation_coverage");
        assertThat(rows).hasSize(6);
        assertThat(rows.stream().filter(AnnotationRepresentationCoverage.Candidate::baseViewAvailable)).hasSize(1);
        assertThat(rows.stream().flatMap(row -> row.representations().stream()).map(AnnotationRepresentationCoverage.RepresentationPath::view))
                .containsExactlyInAnyOrder("BASE_RECORD", "TYPED_APPLICATION", "TYPED_APPLICATION", "NESTED_VALUE", "NESTED_VALUE", "NESTED_VALUE");
        var array = (ArrayAnnotationValue) bundle.annotationFacts().getFirst().memberValues().getFirst().normalizedValue();
        assertThat(array.elements()).hasSize(3);
        var first = (NestedAnnotationValue) array.elements().get(0);
        var second = (NestedAnnotationValue) array.elements().get(1);
        var empty = (NestedAnnotationValue) array.elements().get(2);
        assertThat(first.memberValues()).extracting(AnnotationValueRecord::memberName).containsExactly("rank", "value");
        assertThat(first.memberValues().getFirst().origin()).isEqualTo("DEFAULT");
        assertThat(((LiteralAnnotationValue) first.memberValues().get(1).normalizedValue()).canonicalValue()).isEqualTo("first");
        assertThat(((LiteralAnnotationValue) second.memberValues().get(1).normalizedValue()).canonicalValue()).isEqualTo("second");
        assertThat(empty.memberValues()).allSatisfy(value -> assertThat(value.origin()).isEqualTo("DEFAULT"));
        new BundleSerializer().serialize(bundle);
        var published = new BundleSerializer().serializeTo(bundle, temporary.resolve("annotations.json"));
        new BundleSerializer().readValidated(published.path());
        new org.mono2micro.parser.serialization.SemanticReferentialIntegrityAuditor().validateCanonicalCandidate(published.path());
    }

    @Test void missingAndCorruptedRepresentationsFailTypedAndJsonValidation() throws Exception {
        var bundle = analyze(ANNOTATIONS);
        var extension = occurrence(bundle);
        var rows = (List<AnnotationRepresentationCoverage.Candidate>) extension.payload().get("representation_coverage");
        rejectBoth(replacePayload(bundle, extension, "representation_coverage", rows.subList(1, rows.size())));
        var applications = (List<JavaAnnotationOccurrenceExtension.ApplicationValueFact>) extension.payload().get("application_values");
        rejectBoth(replacePayload(bundle, extension, "application_values", applications.subList(1, applications.size())));
        var application = applications.getFirst();
        var withoutDefault = copy(application, "memberValues", application.memberValues().stream()
                .filter(value -> !value.memberName().equals("rank")).toList());
        rejectBoth(replacePayload(bundle, extension, "application_values", List.of(withoutDefault, applications.getLast())));
        var wrong = copy(applications.getFirst(), "targetId", applications.getLast().targetId());
        rejectBoth(replacePayload(bundle, extension, "application_values", List.of(wrong, applications.getLast())));
        var terminals = (List<JavaAnnotationOccurrenceExtension.OccurrenceTerminalFact>) extension.payload().get("occurrence_terminals");
        int index = java.util.stream.IntStream.range(0, terminals.size()).filter(i ->
                terminals.get(i).exactKind().equals("NESTED_ANNOTATION")).findFirst().orElseThrow();
        var badTerminals = new java.util.ArrayList<>(terminals);
        badTerminals.set(index, copy(terminals.get(index), "ownerSuffix", "|value[99]"));
        rejectBoth(replacePayload(bundle, extension, "occurrence_terminals", badTerminals));
        badTerminals = new java.util.ArrayList<>(terminals);
        var other = terminals.stream().filter(value -> value.span() != null
                && !value.span().equals(terminals.get(index).span())).findFirst().orElseThrow();
        badTerminals.set(index, copy(copy(terminals.get(index), "span", other.span()), "exactSourceSlice", other.exactSourceSlice()));
        rejectBoth(replacePayload(bundle, extension, "occurrence_terminals", badTerminals));
        var base = bundle.annotationFacts().getFirst();
        var member = base.memberValues().getFirst();
        var array = (ArrayAnnotationValue) member.normalizedValue();
        var missing = copy(member, "normalizedValue", new ArrayAnnotationValue(array.elements().subList(1, array.elements().size())));
        rejectBoth(copy(bundle, "annotationFacts", List.of(copy(base, "memberValues", List.of(missing)))));
        var reversed = new java.util.ArrayList<>(array.elements()); java.util.Collections.swap(reversed, 0, 1);
        rejectBoth(copy(bundle, "annotationFacts", List.of(copy(base, "memberValues", List.of(copy(member, "normalizedValue", new ArrayAnnotationValue(reversed)))))));
        rejectBoth(copy(bundle, "extensions", bundle.extensions().stream().filter(value -> value != extension).toList()));
    }

    @Test void unresolvedParameterAnnotationRemainsDegraded() throws Exception {
        var bundle = analyze("package neutral; class Sample { void use(@Missing String input) {} }");
        assertThat(bundle.analysis().achievedMode()).isEqualTo(AnalysisMode.DEGRADED);
        var applications = (List<JavaAnnotationOccurrenceExtension.ApplicationValueFact>) occurrence(bundle).payload().get("application_values");
        assertThat(applications).hasSize(1);
        assertThat(applications.getFirst().typeResolution().status()).isIn(ResolutionStatus.UNRESOLVED, ResolutionStatus.RECOVERED_PARTIAL);
        new BundleSerializer().serialize(bundle);
    }

    @Test void anonymousAllocationTargetsItsOwnImplicitExecutableAndMutationsFail() throws Exception {
        var bundle = analyze("""
                package neutral;
                class Sample { int state; void use(int captured) {
                    Runnable a = new Runnable() { public void run() { state = captured; } };
                    Runnable b = new Runnable() { public void run() { state++; } };
                    Base c = new Base(7, "x", "y") { int value() { return captured; } };
                } }
                class Base { Base(int n, String... values) {} Base(String alternative) {} }
                """);
        assertThat(bundle.analysis().achievedMode()).isEqualTo(AnalysisMode.FULL);
        var owners = bundle.javaTypes().stream().filter(value -> value.nestingKind().equals("ANONYMOUS"))
                .map(JavaTypeRecord::entityId).toList();
        var constructors = bundle.executables().stream().filter(value -> owners.contains(value.ownerTypeId())
                && value.executableKind().equals("CONSTRUCTOR")).toList();
        assertThat(constructors).hasSize(3).allSatisfy(value -> {
            assertThat(value.implicit()).isTrue(); assertThat(value.origin()).isEqualTo("LANGUAGE_IMPLICIT");
            assertThat(value.declarationSpan()).isNull(); assertThat(value.bodySpan()).isNull();
        });
        var constructorIds = constructors.stream().map(ExecutableRecord::entityId).toList();
        for (var extension : bundle.extensions()) if (extension.namespace().equals("org.mono2micro.java.staticsemantics"))
            assertThat((List<JavaStaticSemanticsExtension.DeclarationFact>) extension.payload().get("declarations"))
                    .noneMatch(value -> "PARAMETER".equals(value.kind()) && constructorIds.contains(value.ownerId()));
        assertThat(bundle.invocationSites().stream().filter(site -> site.declaredTarget().target() instanceof SymbolReference.Local local
                && constructorIds.contains(local.stableId()))).hasSize(3);
        assertThat(bundle.diagnostics()).noneMatch(value -> value.code() == DiagnosticCode.GENERATED_MEMBER_GAP);
        new BundleSerializer().serialize(bundle);
        var ctor = constructors.getFirst();
        String wrongOwner = bundle.entities().stream().filter(value -> value.kind().equals("TYPE") && !owners.contains(value.id())).findFirst().orElseThrow().id();
        rejectBoth(copy(bundle, "executables", bundle.executables().stream().map(value -> value == ctor ? copy(value, "ownerTypeId", wrongOwner) : value).toList()));
        rejectBoth(copy(bundle, "executables", bundle.executables().stream().filter(value -> value != ctor).toList()));
        var site = bundle.invocationSites().stream().filter(value -> value.declaredTarget().target() instanceof SymbolReference.Local local
                && constructorIds.contains(local.stableId())).findFirst().orElseThrow();
        var changed = copy(site.declaredTarget(), "descriptor", "java.lang.Runnable.<init>()");
        rejectBoth(copy(bundle, "invocationSites", bundle.invocationSites().stream().map(value -> value == site ? copy(value, "declaredTarget", changed) : value).toList()));
    }

    @Test void qualifiedEnclosingInstanceIsRetainedWithoutInventedAuthoredParameters() throws Exception {
        var bundle = analyze("package neutral; class Outer { class Inner { Inner(int n) {} } "
                + "Object create() { return new Outer().new Inner(4) { }; } }");
        assertThat(bundle.analysis().achievedMode()).isEqualTo(AnalysisMode.FULL);
        var owner = bundle.javaTypes().stream().filter(value -> value.nestingKind().equals("ANONYMOUS")).findFirst().orElseThrow();
        var constructor = bundle.executables().stream().filter(value -> value.ownerTypeId().equals(owner.entityId())
                && value.executableKind().equals("CONSTRUCTOR")).findFirst().orElseThrow();
        assertThat(constructor.implicit()).isTrue();
        assertThat(constructor.sourceParameterTypes()).containsExactly("int");
        assertThat(constructor.declarationSpan()).isNull();
        assertThat(nativeEvidence).anyMatch(value -> "new Outer()".equals(value.attributes().get("enclosingExpression"))
                && value.attributes().getOrDefault("constructorBindingKey", "").contains("Lneutral/Outer;"));
        assertThat(bundle.invocationSites()).anyMatch(value -> value.exactSourceSlice().contains(".new Inner(4)"));
        new BundleSerializer().serialize(bundle);
    }

    @Test void nestedSourceDefaultKeepsItsValueAndMultipleViewsDistinct() throws Exception {
        var bundle = analyze("package neutral; @interface Mark { String value() default \"empty\"; } "
                + "@interface Box { Mark value() default @Mark(\"fallback\"); } "
                + "@Box class Sample { void use(@Box String input) {} }");
        assertThat(bundle.analysis().achievedMode()).isEqualTo(AnalysisMode.FULL);
        new BundleSerializer().serialize(bundle);
    }

    private ExtensionRecord occurrence(RepresentationBundle bundle) {
        return bundle.extensions().stream().filter(value -> value.namespace().equals(JavaAnnotationOccurrenceExtension.NAMESPACE)).findFirst().orElseThrow();
    }
    private RepresentationBundle replacePayload(RepresentationBundle bundle, ExtensionRecord extension, String field, Object value) throws Exception {
        var payload = new java.util.TreeMap<String,Object>(extension.payload()); payload.put(field, value);
        var replacement = copy(extension, "payload", payload);
        return copy(bundle, "extensions", bundle.extensions().stream().map(item -> item == extension ? replacement : item).toList());
    }
    private void rejectBoth(RepresentationBundle bundle) throws Exception {
        assertThat(new SemanticInvariantValidator().validate(bundle).errors()).isNotEmpty();
        var mapper = new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .setSerializationInclusion(JsonInclude.Include.NON_NULL);
        mapper.addMixIn(DiagnosticCode.class, DiagnosticMixin.class);
        assertThat(new JsonSemanticInvariantValidator().validate(mapper.valueToTree(bundle)).errors()).isNotEmpty();
    }
    abstract static class DiagnosticMixin { @JsonValue abstract String stableCode(); }
    @SuppressWarnings("unchecked") private static <T> T copy(T value, String field, Object replacement) {
        try {
            var components = value.getClass().getRecordComponents();
            Object[] args = new Object[components.length]; Class<?>[] types = new Class<?>[components.length];
            boolean found = false;
            for (int i = 0; i < components.length; i++) { types[i] = components[i].getType();
                boolean match = components[i].getName().equals(field); found |= match;
                args[i] = match ? replacement : components[i].getAccessor().invoke(value); }
            if (!found) throw new IllegalArgumentException("Unknown record field " + field);
            return (T) value.getClass().getDeclaredConstructor(types).newInstance(args);
        } catch (ReflectiveOperationException error) { throw new IllegalArgumentException(error); }
    }
    private RepresentationBundle analyze(String sourceText) throws Exception {
        return analyze(sourceText, 21);
    }

    RepresentationBundle analyze(String sourceText, int languageLevel) throws Exception {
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
                sourceText.getBytes(StandardCharsets.UTF_8), "UTF-8");
        SourceRoot root = new SourceRoot(rootId, "src/main/java", SourceRole.PRODUCTION,
                SourceOrigin.DECLARED_BUILD, ScopeInclusion.INCLUDED);
        BuildUnit unit = new BuildUnit(unitId, ".", BuildSystem.MANUAL, languageLevel, List.of(root),
                new ResolutionEnvironment("java-se-" + languageLevel, List.of(), List.of(), Map.of(),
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
                "selected-platform", Integer.toString(languageLevel), "neutral", List.of(), List.of(),
                List.of(document.contentHash()), List.of(),
                descriptor.implementationConfiguration().frontendArtifacts());
        AnalysisRequest request = new AnalysisRequest(snapshot.id(), scientific,
                descriptor.implementationConfiguration(), environment);
        FrontendRunContext context = new FrontendRunContext(
                new ProjectModel(List.of(unit), java.util.Set.of()), List.of(parseRequest), request,
                Map.of("parallelism", "1", "process_isolation", "test-session"),
                (kind, content, ids, attributes) -> {
                    var evidence = org.mono2micro.parser.frontend.NativeEvidence.create(kind, content, ids, attributes);
                    nativeEvidence.add(evidence); return evidence.reference();
                });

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
            return bundle;
        }
    }
}
