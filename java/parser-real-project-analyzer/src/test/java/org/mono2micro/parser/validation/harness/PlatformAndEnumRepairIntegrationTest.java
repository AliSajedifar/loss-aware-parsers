package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.AnalysisMode;
import org.mono2micro.parser.contract.resolution.*;
import org.mono2micro.parser.representation.*;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.validation.SemanticInvariantValidator;
import org.mono2micro.parser.validation.JsonSemanticInvariantValidator;

class PlatformAndEnumRepairIntegrationTest {
    private RepresentationBundle analyze(String text) throws Exception {
        return new LayeredSemanticSupportIntegrationTest().analyze(text, 8);
    }

    @Test void java8SignaturesRestoreJaxbTypesMembersDefaultsAndLiteralMeaning() throws Exception {
        var b = analyze("""
                package neutral;
                import javax.xml.bind.annotation.*;
                @XmlRootElement @XmlAccessorType(XmlAccessType.FIELD)
                class Sample { @XmlElement(name="address") String address; }
                """);
        assertThat(b.analysis().achievedMode()).isEqualTo(AnalysisMode.FULL);
        assertThat(b.annotationFacts()).hasSize(3).allSatisfy(a -> {
            assertThat(a.annotationType().status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
            assertThat(((SymbolReference.External)a.annotationType().target()).descriptor()).startsWith("javax.xml.bind.annotation.");
            assertThat(a.memberValues()).isNotEmpty().allSatisfy(v ->
                    assertThat(v.resolution().status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL));
        });
        var xml = b.annotationFacts().stream().filter(a -> a.annotationType().descriptor().endsWith("XmlElement")).findFirst().orElseThrow();
        assertThat(xml.memberValues()).hasSize(6);
        var name = xml.memberValues().stream().filter(v -> v.memberName().equals("name")).findFirst().orElseThrow();
        assertThat(((LiteralAnnotationValue)name.normalizedValue()).canonicalValue()).isEqualTo("address");
        assertThat(name.resolution().descriptor()).isEqualTo("javax.xml.bind.annotation.XmlElement.name()");
        assertThat(xml.memberValues()).filteredOn(v -> !v.memberName().equals("name"))
                .allSatisfy(v -> assertThat(v.origin()).isEqualTo("DEFAULT"));
        var accessor = b.annotationFacts().stream().filter(a -> a.annotationType().descriptor().endsWith("XmlAccessorType")).findFirst().orElseThrow();
        assertThat(accessor.memberValues().getFirst().normalizedValue()).isInstanceOfSatisfying(EnumAnnotationValue.class,
                v -> assertThat(v.constantName()).isEqualTo("FIELD"));
        new BundleSerializer().serialize(b);
    }

    @Test void twoEnumsHaveDistinctImplicitHelpersAndPreserveInvocationAndOwnerEvidence() throws Exception {
        var b = analyze("package neutral; enum First { A } enum Second { B } class Sample { void run() { "
                + "First.valueOf(\"A\"); First.values(); Second.valueOf(\"B\"); Second.values(); "
                + "java.lang.Enum.valueOf(First.class, \"A\"); } }");
        assertThat(b.analysis().achievedMode()).isEqualTo(AnalysisMode.FULL);
        var enums = b.javaTypes().stream().filter(t -> t.declarationKind().equals("ENUM")).map(JavaTypeRecord::entityId).toList();
        var helpers = b.executables().stream().filter(e -> enums.contains(e.ownerTypeId())
                && List.of("values()", "valueOf(java.lang.String)").contains(e.declarationSignature())).toList();
        assertThat(helpers).hasSize(4).allSatisfy(e -> {
            assertThat(e.implicit()).isTrue(); assertThat(e.origin()).isEqualTo("LANGUAGE_IMPLICIT");
            assertThat(e.declarationSpan()).isNull(); assertThat(e.bodySpan()).isNull();
            assertThat(e.exactSourceSlice()).isNull(); assertThat(e.varargs()).isFalse();
        });
        var calls = b.invocationSites().stream().filter(s -> s.exactSourceSlice().contains(".value") && !s.exactSourceSlice().startsWith("java.lang.Enum")).toList();
        assertThat(calls).hasSize(4).allSatisfy(s -> {
            assertThat(s.declaredTarget().status()).isEqualTo(ResolutionStatus.RESOLVED_LOCAL);
            var id = ((SymbolReference.Local)s.declaredTarget().target()).stableId();
            assertThat(helpers).anyMatch(e -> e.entityId().equals(id));
        });
        assertThat(calls.stream().map(s -> s.declaredTarget().target()).distinct()).hasSize(4);
        assertThat(b.invocationSites()).filteredOn(s -> s.exactSourceSlice().startsWith("java.lang.Enum"))
                .allSatisfy(s -> assertThat(s.declaredTarget().status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL));
        new BundleSerializer().serialize(b);
        var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(new BundleSerializer().serialize(b).bytes());
        var execs = (com.fasterxml.jackson.databind.node.ArrayNode)json.path("executables");
        for (int i=0;i<execs.size();i++) if (execs.get(i).path("entity_id").asText().equals(helpers.getFirst().entityId())) {execs.remove(i);break;}
        assertThat(new JsonSemanticInvariantValidator().validate(json).errors()).isNotEmpty();
    }

    @Test void invalidEnumArgumentsMissingAnnotationsAndNewerPlatformApisStayUncertain() throws Exception {
        var b = analyze("package neutral; enum First { A } @Missing class Sample { absent.External other; void run() { "
                + "First.valueOf(1); First.values(1); \"\".isBlank(); absent.External.call(); } }");
        assertThat(b.analysis().achievedMode()).isEqualTo(AnalysisMode.DEGRADED);
        assertThat(b.invocationSites()).filteredOn(s -> !s.exactSourceSlice().equals("A"))
                .allSatisfy(s -> assertThat(s.declaredTarget().status()).isIn(ResolutionStatus.UNRESOLVED, ResolutionStatus.RECOVERED_PARTIAL));
        assertThat(b.annotationFacts().getFirst().annotationType().status()).isIn(ResolutionStatus.UNRESOLVED, ResolutionStatus.RECOVERED_PARTIAL);
        assertThat(b.fields()).anyMatch(f -> f.declaredType().status() == ResolutionStatus.RECOVERED_PARTIAL
                || f.declaredType().status() == ResolutionStatus.UNRESOLVED);
        new BundleSerializer().serialize(b);
    }

    @Test void knownGenericDeclarationDoesNotResolveMissingTypeArgumentsOrVendorExceptionHierarchy() throws Exception {
        var b = analyze("package neutral; import java.util.concurrent.atomic.AtomicReference; class Sample { "
                + "AtomicReference<missing.Vendor> field; void run(missing.Vendor value, missing.VendorException ex) { "
                + "AtomicReference<missing.Vendor> ref = new AtomicReference<missing.Vendor>(); "
                + "ref.get(); ref.set(value); ref.compareAndSet(null,value); ex.printStackTrace(); ex.getMessage(); } }");
        assertThat(b.analysis().achievedMode()).isEqualTo(AnalysisMode.DEGRADED);
        assertThat(b.invocationSites()).hasSize(6);
        assertThat(b.invocationSites()).filteredOn(s -> s.exactSourceSlice().equals("ref.get()")
                        || s.exactSourceSlice().startsWith("new AtomicReference"))
                .hasSize(2).allSatisfy(s -> {
                    assertThat(s.declaredTarget().status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
                    assertThat(s.declaredTarget().descriptor()).startsWith("java.util.concurrent.atomic.AtomicReference.");
                });
        assertThat(b.invocationSites()).filteredOn(s -> s.exactSourceSlice().startsWith("ref.set")
                        || s.exactSourceSlice().startsWith("ref.compareAndSet") || s.exactSourceSlice().startsWith("ex."))
                .hasSize(4).allSatisfy(s -> assertThat(s.declaredTarget().status())
                        .isIn(ResolutionStatus.UNRESOLVED, ResolutionStatus.RECOVERED_PARTIAL));
        assertThat(b.fields()).anyMatch(f -> f.declaredType().status() == ResolutionStatus.RECOVERED_PARTIAL);
        var refs = b.extensions().stream().filter(e -> e.namespace().equals("org.mono2micro.java.staticsemantics"))
                .flatMap(e -> ((List<JavaStaticSemanticsExtension.StructuralRelationFact>) e.payload().get("structural_relations")).stream()).toList();
        assertThat(refs).anyMatch(r -> r.resolutionStatus().equals("RECOVERED_PARTIAL"));
        new BundleSerializer().serialize(b);
    }
}
