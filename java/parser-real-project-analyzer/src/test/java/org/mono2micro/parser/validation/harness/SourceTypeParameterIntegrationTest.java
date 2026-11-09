package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.representation.*;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.validation.SemanticInvariantValidator;
import org.mono2micro.parser.validation.JsonSemanticInvariantValidator;
import org.mono2micro.parser.validation.JavaStaticSemanticsSchemaContract;

class SourceTypeParameterIntegrationTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path temporary;
    private RepresentationBundle analyze(String source) throws Exception {
        return new LayeredSemanticSupportIntegrationTest().analyze(source, 8);
    }
    private ExtensionRecord extension(RepresentationBundle b) {
        return b.extensions().stream().filter(e -> e.namespace().equals("org.mono2micro.java.staticsemantics")).findFirst().orElseThrow();
    }
    @SuppressWarnings("unchecked") private List<JavaStaticSemanticsExtension.DeclarationFact> declarations(RepresentationBundle b) {
        return (List<JavaStaticSemanticsExtension.DeclarationFact>)extension(b).payload().get("declarations");
    }
    @SuppressWarnings("unchecked") private List<JavaStaticSemanticsExtension.StructuralRelationFact> relations(RepresentationBundle b) {
        return (List<JavaStaticSemanticsExtension.StructuralRelationFact>)extension(b).payload().get("structural_relations");
    }
    private RepresentationBundle positive() throws Exception {
        return analyze("package neutral; class Sample<T extends Number> { T outer(T x) { return x; } "
                + "<T> T getService(Class<T> type, Object x) { T a = (T)x; return (T)x; } "
                + "<T extends CharSequence> T second(T x) { return x; } }");
    }

    @Test void bundledR3ResourceRetainsItsExactPinnedBytes() throws Exception {
        String resource = "/META-INF/mono2micro/contracts/java-static-semantics-extension-v1-schema-r3.json";
        try (var input = JavaStaticSemanticsSchemaContract.class.getResourceAsStream(resource)) {
            assertThat(input).isNotNull();
            byte[] bytes = input.readAllBytes();
            assertThat(org.mono2micro.parser.contract.Hashing.sha256Hex(bytes))
                    .isEqualTo("008d24b2f123491d204650e24f507c296b2f72b4c40b17e8ce2edc39c80a5757");
            assertThat(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)).contains("\r\n");
        }
        assertThat(JavaStaticSemanticsSchemaContract.loadBundledTypeParameters()).isNotNull();
        assertThat(JavaStaticSemanticsSchemaContract.loadBundledFinal()).isNotNull();
    }

    @Test void nativeTypeVariablesHaveDistinctOwnersBoundsErasureAndRoundTrip() throws Exception {
        var b = positive();
        var parameters = declarations(b).stream().filter(d -> d.kind().equals("TYPE_PARAMETER")).toList();
        assertThat(parameters).hasSize(3);
        assertThat(parameters.stream().map(d -> d.ownerId()).distinct()).hasSize(3);
        assertThat(parameters.stream().map(d -> d.typeParameterErasure())).containsExactlyInAnyOrder(
                "java.lang.Number", "java.lang.Object", "java.lang.CharSequence");
        assertThat(parameters).allSatisfy(d -> {
            assertThat(d.name()).isEqualTo("T"); assertThat(d.sourceOrderOrdinal()).isZero();
            assertThat(d.baseEntityId()).isNull(); assertThat(d.implicit()).isFalse();
            assertThat(d.declaredTypeSyntax()).isEqualTo(d.exactSourceSlice());
        });
        assertThat(b.javaTypes()).hasSize(1);
        var uses = relations(b).stream().filter(r -> r.requestedTarget().equals("T")).toList();
        assertThat(uses).hasSize(9).allSatisfy(r -> {
            assertThat(r.resolutionStatus()).isEqualTo("RESOLVED_LOCAL");
            assertThat(parameters).anyMatch(p -> p.id().equals(r.resolvedTarget()));
        });
        assertThat(b.analysis().achievedMode()).isEqualTo(AnalysisMode.FULL);
        var serializer = new BundleSerializer();
        var bytes = serializer.serialize(b).bytes();
        var canonical = temporary.resolve("positive.json"); java.nio.file.Files.write(canonical, bytes);
        assertThat(new org.mono2micro.parser.serialization.SemanticReferentialIntegrityAuditor().validateCanonicalCandidate(canonical)).hasSize(64);
        var json = serializer.readValidated(bytes);
        var payload = json.path("extensions").findValues("payload").stream()
                .filter(p -> p.has("structural_relations")).findFirst().orElseThrow();
        assertThat(JavaStaticSemanticsSchemaContract.loadBundledTypeParameters().schema().validate(payload)).isEmpty();
        var decoded = new com.fasterxml.jackson.databind.ObjectMapper()
                .setPropertyNamingStrategy(com.fasterxml.jackson.databind.PropertyNamingStrategies.SNAKE_CASE)
                .treeToValue(payload, JavaStaticSemanticsExtension.class);
        assertThat(decoded.declarations()).isEqualTo(declarations(b));
    }

    @Test void absentVariableAndMissingUpperBoundDoNotBecomeObjectOrComplete() throws Exception {
        var b = analyze("package neutral; class Sample { U absent(U x) { return x; } "
                + "<T extends missing.Bound> T bounded(T x) { return x; } }");
        assertThat(b.analysis().achievedMode()).isEqualTo(AnalysisMode.DEGRADED);
        assertThat(relations(b)).filteredOn(r -> r.requestedTarget().equals("U") || r.requestedTarget().equals("missing.Bound"))
                .isNotEmpty().allSatisfy(r -> assertThat(r.resolutionStatus()).isIn("UNRESOLVED", "RECOVERED_PARTIAL"));
        assertThat(declarations(b)).filteredOn(d -> d.kind().equals("TYPE_PARAMETER"))
                .hasSize(1).allSatisfy(d -> assertThat(d.typeParameterErasure()).isNull());
        new BundleSerializer().serialize(b);
    }

    @Test void wrongOwnerShadowingAndDanglingTargetsFailTypedAndJsonValidation() throws Exception {
        var b = positive(); var e = extension(b);
        var p = declarations(b).stream().filter(d -> d.kind().equals("TYPE_PARAMETER")).toList();
        var method = p.stream().filter(d -> d.typeParameterErasure().equals("java.lang.Object")).findFirst().orElseThrow();
        var outer = p.stream().filter(d -> d.typeParameterErasure().equals("java.lang.Number")).findFirst().orElseThrow();
        var use = relations(b).stream().filter(r -> method.id().equals(r.resolvedTarget())).findFirst().orElseThrow();
        for (String wrong : List.of(outer.id(), "extension:" + "a".repeat(64))) {
            var rs = relations(b).stream().map(r -> r == use ? copy(r, "resolvedTarget", wrong) : r).toList();
            Map<String,Object> payload = new java.util.TreeMap<>(e.payload()); payload.put("structural_relations", rs);
            var replacement = copy(e, "payload", payload);
            var bad = copy(b, "extensions", b.extensions().stream().map(item -> item == e ? replacement : item).toList());
            assertThat(new SemanticInvariantValidator().validate(bad).errors()).isNotEmpty();
            var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(new BundleSerializer().serialize(b).bytes());
            json.path("extensions").forEach(x -> x.path("payload").path("structural_relations").forEach(r -> {
                if (r.path("id").asText().equals(use.id())) ((com.fasterxml.jackson.databind.node.ObjectNode)r).put("resolved_target", wrong);
            }));
            assertThat(new JsonSemanticInvariantValidator().validate(json).errors()).isNotEmpty();
            var path = temporary.resolve("negative-" + wrong.substring(10,18) + ".json");
            java.nio.file.Files.write(path, new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(json));
            assertThatThrownBy(() -> new org.mono2micro.parser.serialization.SemanticReferentialIntegrityAuditor().validateCanonicalCandidate(path))
                    .isInstanceOf(RuntimeException.class);
            assertThatThrownBy(() -> new BundleSerializer().readValidated(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(json)))
                    .isInstanceOf(RuntimeException.class);
        }
    }

    @Test void atomicReferenceNeedsApplicableKnownArgumentsNotNameAndArity() throws Exception {
        var b = analyze("package neutral; import java.util.concurrent.atomic.AtomicReference; class Sample { "
                + "void run(AtomicReference<String> known, AtomicReference<missing.Vendor> unknown, missing.Vendor value) { "
                + "known.set(\"x\"); known.compareAndSet(null,\"x\"); unknown.set(value); "
                + "unknown.compareAndSet(null,value); known.set(1); } }");
        assertThat(b.invocationSites()).filteredOn(s -> s.exactSourceSlice().equals("known.set(\"x\")")
                || s.exactSourceSlice().equals("known.compareAndSet(null,\"x\")"))
                .hasSize(2).allSatisfy(s -> assertThat(s.declaredTarget().status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL));
        assertThat(b.invocationSites()).filteredOn(s -> s.exactSourceSlice().startsWith("unknown.") || s.exactSourceSlice().equals("known.set(1)"))
                .hasSize(3).allSatisfy(s -> assertThat(s.declaredTarget().status()).isIn(ResolutionStatus.UNRESOLVED, ResolutionStatus.RECOVERED_PARTIAL));
        new BundleSerializer().serialize(b);
    }

    @SuppressWarnings("unchecked") private static <T> T copy(T value, String field, Object replacement) {
        try {
            var c = value.getClass().getRecordComponents(); Object[] a = new Object[c.length]; Class<?>[] t = new Class<?>[c.length];
            for (int i=0; i<c.length; i++) { t[i]=c[i].getType(); a[i]=c[i].getName().equals(field) ? replacement : c[i].getAccessor().invoke(value); }
            return (T)value.getClass().getDeclaredConstructor(t).newInstance(a);
        } catch (ReflectiveOperationException x) { throw new IllegalArgumentException(x); }
    }
}
