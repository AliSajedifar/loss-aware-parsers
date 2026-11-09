package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.NativeEvidence;
import org.mono2micro.parser.frontend.NativeEvidenceKind;
import org.mono2micro.parser.frontend.ParseStatus;
import org.mono2micro.parser.validation.harness.EvidenceSidecar;
import org.mono2micro.parser.validation.harness.EvidenceSidecarReader;
import org.mono2micro.parser.validation.harness.EvidenceSidecarWriter;
import org.mono2micro.parser.validation.harness.NativeEvidenceCollector;

class JdtScalabilityHardeningTest {
    @TempDir Path temporary;

    @Test
    void largeBuildUnitUsesOneSharedRootAndOneCachedBindingEnvironment() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:scale", "modules/scale",
                List.of("modules/scale/src/main/java"), List.of());
        List<org.mono2micro.parser.frontend.ParseRequest> sources = new ArrayList<>();
        for (int index = 0; index < 256; index++) {
            sources.add(JdtTestSupport.source(build, "file:scale:" + index,
                    "package scale; class Type" + index + " { int value() { return " + index + "; } }"));
        }
        var context = JdtTestSupport.context(provider, List.of(build), sources, Set.of(),
                "DECLARED_TARGETS", List.of());

        try (var environment = new JdtProjectEnvironment(context)) {
            var inputs = environment.orderedInputs();
            var shared = environment.environment(inputs.getFirst(), true);
            assertThat(shared.sourcePaths()).hasSize(1);
            assertThat(inputs).allSatisfy(input -> {
                assertThat(input.isolatedFallback()).isFalse();
                assertThat(input.materializedRoot()).isEqualTo(inputs.getFirst().materializedRoot());
                assertThat(environment.environment(input, true)).isSameAs(shared);
            });
            assertThat(environment.environment(inputs.getFirst(), false)).isNotSameAs(shared);
        }
    }

    @Test
    void duplicateCompilationUnitNamesUseIsolatedFallbacksWithoutCrossContamination() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:duplicates", "modules/duplicates",
                List.of("modules/duplicates/src/main/java"), List.of());
        var left = JdtTestSupport.source(build, "file:duplicate:left",
                "package duplicate; class Same { void leftOnly() {} }");
        var right = JdtTestSupport.source(build, "file:duplicate:right",
                "package duplicate; class Same { void rightOnly() {} }");
        var context = JdtTestSupport.context(provider, List.of(build), List.of(left, right), Set.of(),
                "DECLARED_TARGETS", List.of());

        try (var environment = new JdtProjectEnvironment(context)) {
            assertThat(environment.orderedInputs()).allSatisfy(input -> {
                assertThat(input.isolatedFallback()).isTrue();
                assertThat(environment.environment(input, true).sourcePaths()).hasSize(1);
            });
        }
        try (var session = provider.open(context)) {
            var leftUnit = JdtTestSupport.parse(session, left).unit();
            var rightUnit = JdtTestSupport.parse(session, right).unit();
            assertThat(leftUnit.declarations()).filteredOn(value -> value.kind() == DeclarationKind.METHOD)
                    .extracting(value -> value.simpleName()).contains("leftOnly").doesNotContain("rightOnly");
            assertThat(rightUnit.declarations()).filteredOn(value -> value.kind() == DeclarationKind.METHOD)
                    .extracting(value -> value.simpleName()).contains("rightOnly").doesNotContain("leftOnly");
        }
    }

    @Test
    void sourceInputOrderingDoesNotChangeParsedOrResolvedSemantics() {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:order", "modules/order",
                List.of("modules/order/src/main/java"), List.of());
        var helper = JdtTestSupport.source(build, "file:order:helper",
                "package order; class Helper { static void hit() {} }");
        var use = JdtTestSupport.source(build, "file:order:use",
                "package order; class Use { void run() { Helper.hit(); } }");
        List<org.mono2micro.parser.frontend.ParseRequest> reversed = new ArrayList<>(List.of(helper, use));
        Collections.reverse(reversed);
        var forwardContext = JdtTestSupport.context(provider, List.of(build), List.of(helper, use), Set.of(),
                "DECLARED_TARGETS", List.of());
        var reverseContext = JdtTestSupport.context(provider, List.of(build), reversed, Set.of(),
                "DECLARED_TARGETS", List.of());

        JdtTestSupport.Observation forward;
        JdtTestSupport.Observation reverse;
        try (var session = provider.open(forwardContext)) { forward = JdtTestSupport.parse(session, use); }
        try (var session = provider.open(reverseContext)) { reverse = JdtTestSupport.parse(session, use); }
        assertThat(reverse.unit()).isEqualTo(forward.unit());
        assertThat(reverse.resolutions()).usingRecursiveComparison()
                .ignoringFields("nativeEvidenceReference").isEqualTo(forward.resolutions());
    }

    @Test
    void executionEvidenceIsRetainedButExcludedFromVersionThreeIdentity() {
        String executionKey = NativeEvidence.executionEvidenceAttribute("source-paths");
        String contractKey = NativeEvidence.executionEvidenceAttribute("contract-version");
        Map<String, String> first = Map.of("semantic", "same", executionKey, "C:/tmp/one",
                contractKey, NativeEvidence.EXECUTION_EVIDENCE_CONTRACT_VERSION);
        Map<String, String> second = Map.of("semantic", "same", executionKey, "D:/tmp/two",
                contractKey, NativeEvidence.EXECUTION_EVIDENCE_CONTRACT_VERSION);

        var one = NativeEvidence.create(NativeEvidenceKind.ENVIRONMENT_CONTEXT, "binding environment",
                List.of(), first);
        var two = NativeEvidence.create(NativeEvidenceKind.ENVIRONMENT_CONTEXT, "binding environment",
                List.of(), second);
        assertThat(two.reference()).isEqualTo(one.reference());
        assertThat(two.attributes()).isNotEqualTo(one.attributes());
        assertThat(NativeEvidence.create(NativeEvidenceKind.ENVIRONMENT_CONTEXT, "binding environment",
                List.of(), Map.of("semantic", "changed", executionKey, "D:/tmp/two")).reference())
                .isNotEqualTo(one.reference());

        Map<String, String> legacyAttributes = NativeEvidence.withOperationalLocation(Map.of("semantic", "same"),
                "materialization-root", "C:/legacy/session");
        var legacy = NativeEvidence.create(NativeEvidenceKind.ENVIRONMENT_CONTEXT,
                "root=C:/legacy/session", List.of(), legacyAttributes);
        assertThat(new NativeEvidence(legacy.reference(), legacy.kind(), legacy.content(),
                legacy.canonicalFactIds(), legacy.attributes())).isEqualTo(legacy);
    }

    @Test
    void duplicateCompilationUnitsPreserveEveryExecutionObservationInProductionSidecarPath()
            throws Exception {
        var provider = new JdtFrontendProvider();
        var build = JdtTestSupport.build("unit:production-collision", "modules/collision",
                List.of("root-left/src/main/java", "root-right/src/main/java"), List.of());
        var left = JdtTestSupport.source(build, "file:root-left:p/SameName.java",
                "package p; class SameName {}");
        var right = JdtTestSupport.source(build, "file:root-right:p/SameName.java",
                "package p; class SameName {}");
        var unrelated = JdtTestSupport.source(build, "file:root-left:q/Unrelated.java",
                "package q; class Unrelated {}");
        List<org.mono2micro.parser.frontend.ParseRequest> sources = List.of(left, right, unrelated);
        FrontendRunContext discarded = JdtTestSupport.context(provider, List.of(build), sources, Set.of(),
                "DECLARED_TARGETS", List.of());
        var collector = new NativeEvidenceCollector();
        var context = new FrontendRunContext(discarded.projectModel(), discarded.sourceInputs(),
                discarded.analysisRequest(), discarded.executionControls(), collector);

        try (var session = provider.open(context)) {
            assertThat(sources).allSatisfy(source ->
                    assertThat(JdtTestSupport.parse(session, source).unit().status())
                            .isEqualTo(ParseStatus.PARSED_FULL));
        }

        var environment = collector.evidenceRecords().stream()
                .filter(record -> record.content().equals("Eclipse JDT build-unit environment"))
                .findFirst().orElseThrow();
        assertThat(environment.rawEvidenceVersion()).isEqualTo("stage-7-raw-evidence-v2");
        assertThat(environment.identityContractVersion()).isEqualTo(NativeEvidence.IDENTITY_CONTRACT_VERSION);
        assertThat(environment.attributes()).containsEntry("buildUnitId", build.id());
        assertThat(environment.attributes().keySet())
                .noneMatch(NativeEvidence::isExecutionEvidenceAttribute);
        assertThat(environment.executionObservations()).hasSize(3);
        assertThat(environment.executionObservations().stream()
                .map(value -> value.attributes().get(NativeEvidence.executionEvidenceAttribute("source-paths"))))
                .doesNotHaveDuplicates();

        List<NativeEvidence> raw = collector.nativeRecords().stream()
                .filter(record -> record.reference().equals(environment.reference())).toList();
        assertThat(raw).hasSize(3);
        assertThat(raw).extracting(NativeEvidence::reference).containsOnly(environment.reference());
        assertThat(raw).extracting(NativeEvidence::attributes).doesNotHaveDuplicates();

        String differentSemanticReference = NativeEvidence.create(NativeEvidenceKind.ENVIRONMENT_CONTEXT,
                environment.content(), List.of(), Map.of("buildUnitId", "unit:different",
                        NativeEvidence.executionEvidenceAttribute("source-paths"), "layout"))
                .reference();
        assertThat(differentSemanticReference).isNotEqualTo(environment.reference());

        EvidenceSidecar sidecar = EvidenceSidecar.create("analysis:" + "a".repeat(64),
                "execution:production-collision", "JDT", provider.descriptor(),
                collector.evidenceRecords(), Map.of(), Map.of(), Map.of("test", "production-path"));
        Path first = temporary.resolve("first-sidecar.json");
        Path second = temporary.resolve("second-sidecar.json");
        new EvidenceSidecarWriter().writeNew(first, sidecar);
        new EvidenceSidecarWriter().writeNew(second, sidecar);
        assertThat(Files.readAllBytes(second)).isEqualTo(Files.readAllBytes(first));
        EvidenceSidecar readback = new EvidenceSidecarReader().readValidated(first);
        assertThat(readback).isEqualTo(sidecar);
        assertThat(readback.requireRecord(environment.reference()).executionObservations()).hasSize(3);
    }
}
