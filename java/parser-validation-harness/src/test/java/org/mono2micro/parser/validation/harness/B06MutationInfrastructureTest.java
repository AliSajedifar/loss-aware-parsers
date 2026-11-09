package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Set;
import java.nio.file.Files;
import java.util.TreeSet;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.schema.SchemaRegistry;
import org.mono2micro.parser.serialization.BundleSerializer;
import org.mono2micro.parser.validation.JsonSemanticInvariantValidator;
import org.mono2micro.parser.validation.SchemaValidator;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.contract.resolution.ResolutionStatus;
import org.mono2micro.parser.contract.resolution.SymbolReference;

class B06MutationInfrastructureTest {
    @Test void mutationsExerciseStructuralAndSchemaValidSemanticRejectionWithoutOracleWrites() throws Exception {
        Path fixturePath = Path.of("..", "fixtures", "B06-neutral-export").toAbsolutePath().normalize();
        var fixture = new SyntheticFixtureLoader().load(fixturePath);
        var completed = new SyntheticFixtureExecutor().execute(fixture);
        var valid = new BundleSerializer().readValidated(completed.serialized().bytes());
        var schema = new SchemaValidator(new SchemaRegistry());
        var semantics = new JsonSemanticInvariantValidator();
        var mutator = new BundleMutator();
        Set<BundleMutation> structurallyInvalid = EnumSet.of(
                BundleMutation.DELETE_REPOSITORY_PROVENANCE,
                BundleMutation.DELETE_REQUIRED_SPAN,
                BundleMutation.DELETE_ANNOTATION_PROVENANCE);
        Set<BundleMutation> exercised = EnumSet.allOf(BundleMutation.class);

        for (BundleMutation mutation : exercised) {
            var mutated = mutator.mutate(valid, mutation);
            var schemaReport = schema.validate(mutated);
            var semanticReport = semantics.validate(mutated);
            if (structurallyInvalid.contains(mutation)) {
                assertThat(schemaReport.valid()).as(mutation.name()).isFalse();
            } else {
                assertThat(schemaReport.valid()).as(mutation.name() + " remains schema-valid").isTrue();
                assertThat(semanticReport.valid()).as(mutation.name() + " is semantically rejected").isFalse();
            }
        }
        fixture.oracleSnapshot().assertUnchanged();
    }

    @Test void B06ContainsActiveAnnotationAndCommentMutationSubjects() throws Exception {
        Path fixturePath = Path.of("..", "fixtures", "B06-neutral-export").toAbsolutePath().normalize();
        var fixture = new SyntheticFixtureLoader().load(fixturePath);
        var valid = new BundleSerializer().readValidated(new SyntheticFixtureExecutor().execute(fixture)
                .serialized().bytes());

        assertThat(valid.path("annotation_facts")).hasSize(1);
        assertThat(valid.path("comment_facts")).hasSize(3);
        assertThat(new BundleMutator().mutate(valid, BundleMutation.DELETE_ANNOTATION_PROVENANCE))
                .isNotEqualTo(valid);
        assertThat(new BundleMutator().mutate(valid, BundleMutation.CORRUPT_COMMENT_OWNERSHIP))
                .isNotEqualTo(valid);
        assertThat(valid.path("relations")).allSatisfy(relation ->
                assertThat(relation.path("kind").asText()).isIn(
                        "DECLARES_TYPE", "DECLARES_EXECUTABLE", "DECLARES_FIELD", "INVOKES_DECLARED"));
        assertThat(valid.path("relations")).filteredOn(relation ->
                "INVOKES_DECLARED".equals(relation.path("kind").asText())).allSatisfy(relation -> {
                    var site = valid.path("invocation_sites").findValues("id").stream()
                            .filter(id -> id.asText().equals(relation.path("site_id").asText())).findFirst();
                    assertThat(site).isPresent();
                    assertThat(relation.has("declared_target")).isTrue();
                    assertThat(relation.path("requirement_refs").toString()).doesNotContain("JPR-REL-003");
                });
    }

    @Test void b06LexicalUniverseIsExactlyNineReproducibleNonPackageFacts() throws Exception {
        Path fixturePath = Path.of("..", "fixtures", "B06-neutral-export").toAbsolutePath().normalize();
        var bundle = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixturePath)).bundle();

        assertThat(bundle.lexicalFacts()).extracting(value -> value.rawText()).containsExactlyInAnyOrder(
                "Flag", "Neutral", "Member", "Local", "value", "source", "target", "field", "anonymous");
        assertThat(bundle.lexicalFacts()).hasSize(9)
                .noneMatch(value -> "PACKAGE".equals(value.identifierRole()));
        var file = bundle.sourceFiles().getFirst();
        var entities = bundle.entities().stream().collect(java.util.stream.Collectors.toMap(
                value -> value.id(), value -> value));
        var identities = new IdentityService();
        bundle.lexicalFacts().forEach(fact -> {
            var target = entities.get(fact.targetId());
            var key = IdentityKeyBuilders.lexicalFact(file.semanticKey(), target.semanticKey(),
                    fact.identifierRole(),
                    fact.span().startUtf8Byte(), fact.span().endUtf8Byte());
            assertThat(fact.semanticKey()).isEqualTo(key.canonicalString());
            assertThat(fact.id()).isEqualTo(identities.idFor(key).value());
        });
        var anonymous = bundle.lexicalFacts().stream().filter(value -> value.rawText().equals("anonymous"))
                .findFirst().orElseThrow();
        assertThat(anonymous.identifierRole()).isEqualTo("LOCAL");
        assertThat(entities.get(anonymous.targetId()).name()).isEqualTo("source");
        assertThat(bundle.executables()).filteredOn(value -> value.implicit()).allSatisfy(executable ->
                assertThat(bundle.lexicalFacts()).extracting(value -> value.targetId())
                        .doesNotContain(executable.entityId()));
    }

    @Test void checkedInMutationManifestExactlyMatchesExecutableMutationCatalog() throws Exception {
        Path manifest = Path.of("..", "fixtures", "B06-neutral-export", "mutations", "cases.yaml")
                .toAbsolutePath().normalize();
        var document = new ObjectMapper(new YAMLFactory()).readTree(Files.readAllBytes(manifest));
        Set<String> declared = new TreeSet<>();
        document.path("cases").forEach(value -> declared.add(value.asText()));
        Set<String> executable = new TreeSet<>();
        EnumSet.allOf(BundleMutation.class).forEach(value -> executable.add(value.name()));

        assertThat(declared).containsExactlyElementsOf(executable);
        assertThat(document.path("normal_verification_rewrites_oracle").asBoolean()).isFalse();
    }

    @Test void resolvedFieldAndInvocationReceiversRetainTheirStaticTypeEvidence() throws Exception {
        Path fixturePath = Path.of("..", "fixtures", "B06-neutral-export").toAbsolutePath().normalize();
        var bundle = new SyntheticFixtureExecutor().execute(new SyntheticFixtureLoader().load(fixturePath)).bundle();

        assertThat(bundle.fields()).singleElement().satisfies(field -> {
            assertThat(field.declaredType().status()).isEqualTo(ResolutionStatus.RESOLVED_EXTERNAL);
            assertThat(field.declaredType().target()).isInstanceOfSatisfying(
                    SymbolReference.External.class,
                    target -> assertThat(target.descriptor()).isEqualTo("java.lang.String"));
        });
        assertThat(bundle.invocationSites()).filteredOn(site -> "field.toString()".equals(site.lexicalDescriptor()))
                .singleElement().satisfies(site -> {
                    assertThat(site.receiverStaticTypeReference())
                            .isEqualTo(site.declaredTarget().receiverTypeReference())
                            .isEqualTo(site.declaredTarget().declaringTypeReference());
                    assertThat(site.receiverStaticTypeReference()).isInstanceOfSatisfying(
                            SymbolReference.External.class,
                            receiver -> assertThat(receiver.descriptor()).isEqualTo("java.lang.String"));
                });
        assertThat(bundle.invocationSites()).filteredOn(site -> "target()".equals(site.lexicalDescriptor()))
                .singleElement().satisfies(site -> assertThat(site.receiverStaticTypeReference())
                        .isEqualTo(site.declaredTarget().receiverTypeReference())
                        .isInstanceOf(SymbolReference.Local.class));
    }
}
