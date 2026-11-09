package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.contract.resolution.ExternalOrigin;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.coverage.CoverageDimension;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.representation.SourceParseStatus;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.validation.JsonSemanticInvariantValidator;

class B01FieldSupportTest {
    private static final PublicOracleFixtures SELECTION = PublicOracleFixtures.current();
    private final Path fixture = SELECTION.packageRoot().resolve("fixtures/B01-incomplete-classpath");

    @Test void preservesExactFieldFactAcrossCompleteAndIncompleteResolution() throws Exception {
        var loader = new SyntheticFixtureLoader();
        var baseline = SELECTION.executeReference(loader.loadVariant(fixture, "baseline")).bundle();
        var removed = SELECTION.executeReference(loader.loadVariant(fixture, "removed-dependency")).bundle();

        assertThat(baseline.fields()).singleElement().satisfies(field -> {
            assertThat(field.exactSourceSlice()).isEqualTo("Missing field;");
            assertThat(field.declarationSpan().startUtf8Byte()).isEqualTo(57);
            assertThat(field.declarationSpan().endUtf8Byte()).isEqualTo(71);
            assertThat(field.declaredType().status()).isEqualTo(ResolutionStatus.RESOLVED_LOCAL);
        });
        assertThat(removed.fields()).singleElement().satisfies(field -> {
            assertThat(field.entityId()).isEqualTo(baseline.fields().getFirst().entityId());
            assertThat(field.exactSourceSlice()).isEqualTo("Missing field;");
            assertThat(field.declaredType().status()).isEqualTo(ResolutionStatus.UNRESOLVED);
        });
        assertThat(baseline.entities()).extracting(value -> value.id())
                .containsAll(removed.entities().stream().map(value -> value.id()).toList());
        assertThat(baseline.entities()).hasSize(8);
        assertThat(removed.entities()).hasSize(5);
    }

    @Test void requiredFieldCannotDisappearBehindUnchangedCoverage() throws Exception {
        var fixtureInput = new SyntheticFixtureLoader().loadVariant(fixture, "removed-dependency");
        var completed = SELECTION.executeReference(fixtureInput);
        var valid = new BundleSerializer().readValidated(completed.serialized().bytes());
        var mutation = new BundleMutator().mutate(valid, BundleMutation.SILENT_FIELD_LOSS);

        assertThat(new JsonSemanticInvariantValidator().validate(mutation).valid()).isFalse();
        fixtureInput.oracleSnapshot().assertUnchanged();
    }

    @Test void caOneInventoryAndBaselineUniverseEmergeFromBothControlledSources() throws Exception {
        var baseline = SELECTION.executeReference(
                new SyntheticFixtureLoader().loadVariant(fixture, "baseline")).bundle();

        assertThat(baseline.repositorySnapshots()).singleElement().satisfies(snapshot -> {
            assertThat(snapshot.contentManifestHash())
                    .isEqualTo("f6ce3cef3174677a9804063b1316b4640aef3ddc8ae855691c775f9dddf565d4");
            assertThat(snapshot.id())
                    .isEqualTo("snapshot:87145178a3200c02cb72ea94ac6918b5ce7674181fd6d853f88def0fa1d232b4");
        });
        assertThat(baseline.sourceFiles()).extracting(value -> value.path()).containsExactlyInAnyOrder(
                "project/src/main/java/app/UsesMissing.java",
                "dependency/src/main/java/dep/Missing.java");
        assertThat(baseline.entities()).hasSize(8);
        assertThat(baseline.relations()).filteredOn(value -> "INVOKES_DECLARED".equals(value.kind())).hasSize(2);
        assertThat(baseline.coverage().observedCandidates()).isEqualTo(25);
        assertThat(baseline.coverage().events()).filteredOn(event ->
                event.candidate().dimension() == CoverageDimension.FILE).hasSize(2);

        String missingType = baseline.entities().stream().filter(entity -> "dep.Missing".equals(entity.qualifiedName()))
                .findFirst().orElseThrow().id();
        assertThat(baseline.executables()).filteredOn(executable -> executable.ownerTypeId().equals(missingType)
                        && "CONSTRUCTOR".equals(executable.executableKind()))
                .singleElement().satisfies(executable -> {
                    assertThat(executable.origin()).isEqualTo("HANDWRITTEN");
                    assertThat(executable.implicit()).isFalse();
                    assertThat(executable.declarationSignature()).isEqualTo("<init>()");
                });
    }

    @Test void removedDependencyRemainsAuditableAndLocalCallDoesNotDegrade() throws Exception {
        var loader = new SyntheticFixtureLoader();
        var baseline = SELECTION.executeReference(loader.loadVariant(fixture, "baseline")).bundle();
        var removed = SELECTION.executeReference(loader.loadVariant(fixture, "removed-dependency")).bundle();

        assertThat(removed.sourceRoots()).filteredOn(root -> root.path().equals("dependency/src/main/java"))
                .singleElement().satisfies(root -> assertThat(root.inclusionState()).isEqualTo("UNRESOLVED"));
        assertThat(removed.sourceFiles()).filteredOn(file -> file.path().endsWith("dep/Missing.java"))
                .singleElement().satisfies(file -> {
                    assertThat(file.inclusionState()).isEqualTo("UNRESOLVED");
                    assertThat(file.parseStatus()).isEqualTo(SourceParseStatus.NOT_ATTEMPTED);
                });
        assertThat(removed.coverage().events()).filteredOn(event ->
                        event.candidate().dimension() == CoverageDimension.SCOPE
                                && event.terminalState().name().equals("CLASSIFIED_FAILURE"))
                .singleElement().satisfies(event -> assertThat(event.causeCode()).isEqualTo("ROOT_UNRESOLVED"));

        var baselineLocal = baseline.invocationSites().stream()
                .filter(site -> "local()".equals(site.lexicalDescriptor())).findFirst().orElseThrow();
        var baselineMissing = baseline.invocationSites().stream()
                .filter(site -> "Missing.call()".equals(site.lexicalDescriptor())).findFirst().orElseThrow();
        var removedLocal = removed.invocationSites().stream()
                .filter(site -> "local()".equals(site.lexicalDescriptor())).findFirst().orElseThrow();
        var localizedCall = (SymbolReference.Local) baselineMissing.declaredTarget().target();
        var declaration = baseline.entities().stream().filter(entity -> entity.id().equals(localizedCall.stableId()))
                .findFirst().orElseThrow();
        assertThat(localizedCall.descriptor()).isEqualTo(declaration.signature()).isEqualTo("call()");
        assertThat(baselineMissing.declaredTarget().descriptor()).isEqualTo("dep.Missing.call()");
        assertThat(baselineMissing.receiverStaticTypeReference())
                .isEqualTo(baselineMissing.declaredTarget().receiverTypeReference())
                .isInstanceOfSatisfying(SymbolReference.Local.class,
                        reference -> assertThat(reference.descriptor()).isEqualTo("dep.Missing"));
        assertThat(baselineLocal.receiverStaticTypeReference())
                .isEqualTo(baselineLocal.declaredTarget().receiverTypeReference());
        assertThat(removedLocal.receiverStaticTypeReference())
                .isEqualTo(removedLocal.declaredTarget().receiverTypeReference())
                .isEqualTo(baselineLocal.receiverStaticTypeReference());
        assertThat(removedLocal.declaredTarget().status()).isEqualTo(ResolutionStatus.RESOLVED_LOCAL);
        assertThat(((SymbolReference.Local) removedLocal.declaredTarget().target()).stableId())
                .isEqualTo(((SymbolReference.Local) baselineLocal.declaredTarget().target()).stableId());
    }

    @Test void loaderCanonicalizesControlledExternalAuthoritiesAndPreservesJavaBase() throws Exception {
        var loader = new SyntheticFixtureLoader();

        var b01 = loader.loadVariant(fixture, "baseline").frontendDefinition().resolutions();
        var b01Type = external(b01.get(2L));
        var b01CallResult = b01.get(20L);
        var b01Call = external(b01CallResult);
        assertThat(b01Type.origin())
                .isEqualTo(fixtureOrigin(fixture, "fixture:dependency", List.of(
                        "dependency/src/main/java/dep/Missing.java")))
                .matches("fixture:dependency@sha256:[0-9a-f]{64}");
        assertThat(ExternalOrigin.isAttributed(b01Type.origin())).isTrue();
        assertThat(b01Type.externalId())
                .isEqualTo(externalId(b01Type.origin(), "dep.Missing", ""))
                .isNotEqualTo("external:567c53cba98b8ac044e8b0d632fe0fde3cd73308e23e5147d4e3452c1168f265");
        assertThat(b01Call.origin()).isEqualTo(b01Type.origin());
        assertThat(b01Call.externalId())
                .isEqualTo(externalId(b01Type.origin(), "dep.Missing", "call()"))
                .isNotEqualTo("external:4668d7f112ca171894a6d9da510b2fd71ab714d72de11d597f8addee7bdb9b5e");
        assertThat(b01CallResult.declaringTypeReference()).isEqualTo(b01Type);
        assertThat(b01CallResult.receiverTypeReference()).isEqualTo(b01Type);

        Path b02Fixture = SELECTION.packageRoot().resolve("fixtures/B02-missing-module");
        var b02App = loader.loadTopology(b02Fixture, "complete").buildUnits().stream()
                .flatMap(unit -> unit.files().stream())
                .filter(file -> file.relativePath().endsWith("app/UseShared.java"))
                .findFirst().orElseThrow();
        var b02Type = external(b02App.frontendDefinition().resolutions().get(2L));
        assertThat(b02Type.origin())
                .isEqualTo(fixtureOrigin(b02Fixture, "fixture:modules/lib", List.of(
                        "modules/lib/src/main/java/api/Target.java",
                        "modules/lib/src/main/java/dup/Shared.java")))
                .matches("fixture:modules/lib@sha256:[0-9a-f]{64}");
        assertThat(ExternalOrigin.isAttributed(b02Type.origin())).isTrue();
        assertThat(b02Type.externalId())
                .isEqualTo(externalId(b02Type.origin(), "api.Target", ""))
                .isNotEqualTo("external:cfc6e1639de8977c94f4e3359069917b7adba5940af6d46067a5761cddecef09");

        Path b06Fixture = SELECTION.packageRoot().resolve("fixtures/B06-neutral-export");
        var javaBase = loader.load(b06Fixture).frontendDefinition().resolutions();
        var stringType = external(javaBase.get(4L));
        var toStringResult = javaBase.get(21L);
        var toString = external(toStringResult);
        assertThat(stringType.origin()).isEqualTo("java.base");
        assertThat(ExternalOrigin.isAttributed(stringType.origin())).isTrue();
        assertThat(stringType.externalId())
                .isEqualTo("external:f0d8d6a83872c2e3ebb6000a4fa783881db81c94d9fad79449c1fe918d6b804b")
                .isEqualTo(externalId("java.base", "java.lang.String", ""));
        assertThat(toString.origin()).isEqualTo("java.base");
        assertThat(toString.externalId())
                .isEqualTo(externalId("java.base", "java.lang.String", "toString()"));
        assertThat(toStringResult.declaringTypeReference()).isEqualTo(stringType);
        assertThat(toStringResult.receiverTypeReference()).isEqualTo(stringType);
    }

    private static SymbolReference.External external(ResolutionResult<SymbolReference> result) {
        assertThat(result).isNotNull();
        assertThat(result.status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
        assertThat(result.target()).isInstanceOf(SymbolReference.External.class);
        return (SymbolReference.External) result.target();
    }

    private static String externalId(String origin, String binaryName, String signature) {
        return new IdentityService().idFor(IdentityKeyBuilders.externalSymbol(
                origin, binaryName, signature)).value();
    }

    private static String fixtureOrigin(Path root, String legacyOrigin,
                                        List<String> controlledSources) throws Exception {
        StringBuilder framed = new StringBuilder("fixture-external-origin-v1\n")
                .append(legacyOrigin).append('\n');
        for (String source : controlledSources.stream().sorted().toList()) {
            framed.append(source.length()).append(':').append(source).append('=')
                    .append(Hashing.sha256Hex(Files.readAllBytes(root.resolve(source))))
                    .append('\n');
        }
        return legacyOrigin + "@sha256:" + Hashing.sha256Hex(framed.toString());
    }
}
