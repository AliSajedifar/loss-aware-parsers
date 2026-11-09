package org.mono2micro.parser.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mono2micro.parser.contract.resolution.*;
import org.mono2micro.parser.representation.*;

/** Controlled alias variants exercise the production recursion without introducing a production seam. */
class FieldReferenceDescriptorLocalizationTest {
    private static final String FILE = "file:" + "a".repeat(64);
    private static final String DECL = "file:" + "b".repeat(64);
    private static final String ID = "field:" + "1".repeat(64);
    private static final String SECOND = "field:" + "2".repeat(64);
    private static final String ALIAS = "external:" + "c".repeat(64);
    private static final String ORIGIN = "jdt-source-binding@sha256:" + "d".repeat(64);
    private static final String DESC = "p.Constants.CODE_200";
    private final SymbolReference.External external = new SymbolReference.External(ALIAS, DESC, ORIGIN);

    @Test void dtR1ExactFieldIdentityKeepsQualifiedReferenceAndResolutionEvidence() throws Exception {
        var input = member(external, DESC);
        var output = mapMember(input, aliases(List.of(ID)), fields(), true);
        var expected = new SymbolReference.Local(ID, DESC);
        assertThat(output.resolution().status()).isEqualTo(ResolutionStatus.RESOLVED_LOCAL);
        assertThat(output.resolution().target()).isEqualTo(expected);
        assertThat(output.resolution()).usingRecursiveComparison().ignoringFields("status", "target")
                .isEqualTo(input.resolution());
        assertThat(output).usingRecursiveComparison().ignoringFields("resolution", "normalizedValue.constantReference")
                .isEqualTo(input);
        assertThat(((ConstantAnnotationValue) output.normalizedValue()).constantReference()).isEqualTo(expected);
        assertThat(((ConstantAnnotationValue) output.normalizedValue()).value())
                .isEqualTo(new LiteralAnnotationValue("STRING", "200"));
        assertThat(fields().get(ID).name()).isEqualTo("CODE_200");
        assertThat(fields().get(ID).qualifiedName()).isNull();
        assertThat(mapMember(output, Map.of(), fields(), true)).isEqualTo(output);
    }

    @Test void dtR3CanonicalLocalAndRealBinaryReferencesStayIdentical() throws Exception {
        for (SymbolReference ref : List.of(new SymbolReference.Local(ID, "CODE_200"),
                new SymbolReference.External(ALIAS, DESC, "maven:example:constants:1"))) {
            assertThat(reference(ref, "FIELD", Map.of(), fields(), true)).isSameAs(ref);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"missing", "nonvisible", "wrong-kind"})
    void dtR3AbsentInvisibleOrWrongKindCannotResolveByDescriptor(String variant) throws Exception {
        var entities = variant.equals("wrong-kind")
                ? Map.of(ID, entity(ID, "TYPE", "CODE_200", DESC, null)) : fields();
        var index = variant.equals("missing") ? Map.<String, Map<String, List<String>>>of() : aliases(List.of(ID));
        var output = mapMember(member(external, DESC), index, entities, !variant.equals("nonvisible"));
        assertThat(output.resolution().status()).isEqualTo(ResolutionStatus.UNRESOLVED);
        assertThat(output.resolution().target()).isNull();
        assertThat(output.resolution().candidates()).isEmpty();
        assertThat(output.resolution().causeCode()).isEqualTo("EXACT_SOURCE_ALIAS_NOT_VISIBLE");
        assertThat(output.resolution().descriptor()).isEqualTo(DESC);
        assertThat(output.resolution().diagnosticIds()).containsExactly("diagnostic:retained");
        assertThat(output.resolution().nativeEvidenceReference()).isEqualTo("native-evidence:retained");
        assertThat(((ConstantAnnotationValue) output.normalizedValue()).constantReference())
                .isEqualTo(new SymbolReference.Unresolved(DESC, "FIELD"));
    }

    @Test void dtR3MultipleVisibleFieldsKeepPriorAmbiguityAndBareCandidateDescriptors() throws Exception {
        var fields = Map.of(ID, fields().get(ID), SECOND, entity(SECOND, "FIELD", "CODE_200", null, null));
        var output = mapMember(member(external, DESC), aliases(List.of(SECOND, ID)), fields, true);
        assertThat(output.resolution().status()).isEqualTo(ResolutionStatus.AMBIGUOUS);
        assertThat(output.resolution().target()).isNull();
        assertThat(output.resolution().causeCode()).isEqualTo("EXACT_VISIBLE_SOURCE_ALIAS_AMBIGUOUS");
        assertThat(output.resolution().candidates()).containsExactly(
                new SymbolReference.Local(ID, "CODE_200"), new SymbolReference.Local(SECOND, "CODE_200"));
        assertThat(output.resolution().descriptor()).isEqualTo(DESC);
        assertThat(output.resolution().diagnosticIds()).containsExactly("diagnostic:retained");
    }

    @Test void dtR3CandidatesWrappersRetainEmptySingleAndMultipleCardinalityRules() throws Exception {
        var binary = new SymbolReference.External("external:" + "e".repeat(64), "binary.FIELD", "library:fixture");
        var wrapper = new SymbolReference.Candidates(List.of(external, external), "wrapper-descriptor");
        assertThat(reference(wrapper, "FIELD", aliases(List.of(ID)), fields(), true))
                .isEqualTo(new SymbolReference.Local(ID, DESC));
        assertThat(reference(wrapper, "FIELD", Map.of(), fields(), true))
                .isEqualTo(new SymbolReference.Unresolved("wrapper-descriptor", "FIELD"));
        var multiple = (SymbolReference.Candidates) reference(
                new SymbolReference.Candidates(List.of(external, binary), "wrapper-descriptor"),
                "FIELD", aliases(List.of(ID)), fields(), true);
        assertThat(multiple.descriptor()).isEqualTo("wrapper-descriptor");
        assertThat(multiple.values()).containsExactlyInAnyOrder(new SymbolReference.Local(ID, DESC), binary);
    }

    @ParameterizedTest @ValueSource(strings = {"missing", "wrong"})
    void dtR3OpaqueAliasWithoutAttributedSourceOriginStillFails(String variant) {
        var bad = new SymbolReference.External(ALIAS, DESC, variant.equals("missing") ? null : "library:wrong");
        assertThatThrownBy(() -> reference(bad, "FIELD", aliases(List.of(ID)), fields(), true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Opaque source-binding alias lost its attributed source origin");
    }

    @ParameterizedTest @ValueSource(strings = {"TYPE", "EXECUTABLE"})
    void dtR4NonFieldReferencesKeepPriorCanonicalDeclarationDescriptor(String kind) throws Exception {
        String id = (kind.equals("TYPE") ? "type:" : "exec:") + "1".repeat(64);
        var e = entity(id, kind, "call", kind.equals("TYPE") ? "p.Target" : null,
                kind.equals("EXECUTABLE") ? "call()" : null);
        assertThat(reference(external, kind, aliases(List.of(id)), Map.of(id, e), true))
                .isEqualTo(new SymbolReference.Local(id, kind.equals("TYPE") ? "p.Target" : "call()"));
    }

    @Test void dtR5InconsistentIncomingResolutionIsNotConcealed() throws Exception {
        var input = member(external, "corrupt.resolution.descriptor");
        var output = mapMember(input, aliases(List.of(ID)), fields(), true);
        assertThat(output.resolution().descriptor()).isEqualTo("corrupt.resolution.descriptor");
        assertThat(output.resolution().target()).isEqualTo(new SymbolReference.Local(ID, DESC));
        assertThat(((ConstantAnnotationValue) output.normalizedValue()).constantReference())
                .isEqualTo(output.resolution().target());
        assertThat(output.resolution().descriptor()).isNotEqualTo(((SymbolReference.Local) output.resolution().target()).descriptor());
    }

    private AnnotationValueRecord member(SymbolReference target, String descriptor) {
        var resolution = new ResolutionResult<SymbolReference>(true, true, ResolutionStatus.RESOLVED_EXTERNAL,
                target, List.of(), descriptor, null, List.of("diagnostic:retained"), null, null, "native-evidence:retained");
        return new AnnotationValueRecord("responseCode", "CONSTANT", "Constants.CODE_200",
                new ConstantAnnotationValue(target, new LiteralAnnotationValue("STRING", "200")), "EXPLICIT", resolution);
    }
    private Map<String, EntityRecord> fields() { return Map.of(ID, entity(ID, "FIELD", "CODE_200", null, null)); }
    private EntityRecord entity(String id, String kind, String name, String qualified, String signature) {
        return new EntityRecord(id, "fixture:" + id, kind, name, qualified, signature, null, DECL,
                null, null, "DECLARED_SOURCE", "INCLUDED", List.of(), List.of());
    }
    private Map<String, Map<String, List<String>>> aliases(List<String> ids) {
        return Map.of("module:constants", Map.of(ALIAS, ids));
    }
    private Object index(Map<String, Map<String, List<String>>> aliases) throws Exception {
        var cls = Class.forName(RunLevelReferenceLocalizer.class.getName() + "$AliasIndex");
        var constructor = cls.getDeclaredConstructor(Map.class); constructor.setAccessible(true);
        return constructor.newInstance(aliases);
    }
    private Object invoke(String method, Object... args) throws Exception {
        var selected = Arrays.stream(RunLevelReferenceLocalizer.class.getDeclaredMethods())
                .filter(m -> m.getName().equals(method)).findFirst().orElseThrow();
        selected.setAccessible(true);
        try { return selected.invoke(new RunLevelReferenceLocalizer(), args); }
        catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            throw failure;
        }
    }
    private Map<String, List<String>> dependencies(boolean visible) {
        return Map.of("module:use", visible ? List.of("module:constants") : List.of(), "module:constants", List.of());
    }
    private SymbolReference reference(SymbolReference input, String kind,
            Map<String, Map<String, List<String>>> aliases, Map<String, EntityRecord> entities, boolean visible) throws Exception {
        return (SymbolReference) invoke("reference", input, kind, FILE, index(aliases), entities,
                Map.of(FILE, "module:use", DECL, "module:constants"), dependencies(visible));
    }
    private AnnotationValueRecord mapMember(AnnotationValueRecord input,
            Map<String, Map<String, List<String>>> aliases, Map<String, EntityRecord> entities, boolean visible) throws Exception {
        return (AnnotationValueRecord) invoke("annotationValue", input, FILE, index(aliases), entities,
                Map.of(FILE, "module:use", DECL, "module:constants"), dependencies(visible));
    }
}
