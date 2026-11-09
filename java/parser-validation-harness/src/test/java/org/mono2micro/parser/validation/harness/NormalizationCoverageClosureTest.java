package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.coverage.TerminalState;
import org.mono2micro.parser.frontend.FrontendDescriptor;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.NormalizationDrop;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.frontend.ParsedUnit;
import org.mono2micro.parser.frontend.ParserFrontendProvider;
import org.mono2micro.parser.frontend.ParserFrontendSession;
import org.mono2micro.parser.serialization.BundleSerializer;

class NormalizationCoverageClosureTest {
    private static final Path B05 = Path.of("..", "fixtures", "B05-annotations")
            .toAbsolutePath().normalize();

    @Test void annotationDropFromANeutralFrontendReachesTypedSchemaReadbackAndJsonValidation() throws Exception {
        var topology = new SyntheticFixtureLoader().loadTopology(B05, "semantically-resolved");
        var execution = new SyntheticFixtureExecutor().executeTopologyWithProviderDecorator(topology,
                provider -> addingAnnotationObservationDrop(provider, "annotation"));

        var event = execution.bundle().coverage().events().stream()
                .filter(value -> value.candidate().dimension().name().equals("ANNOTATION"))
                .filter(value -> value.candidate().kind().equals("annotation.record"))
                .filter(value -> "CONTROLLED_NORMALIZATION_DROP".equals(value.causeCode()))
                .findFirst().orElseThrow();
        assertThat(event.terminalState()).isEqualTo(TerminalState.DROPPED_EXPLICIT);
        assertThat(event.causeCode()).isEqualTo("CONTROLLED_NORMALIZATION_DROP");
        assertThat(execution.bundle().coverage().denominatorDefinitions())
                .containsKey("annotation.record").doesNotContainKey("annotation");
        assertThat(execution.bundle().diagnostics()).anySatisfy(diagnostic ->
                assertThat(diagnostic.code().stableCode()).isEqualTo("M2M-NORMALIZATION-DROP"));

        var serializer = new BundleSerializer();
        var serialized = serializer.serialize(execution.bundle());
        assertThat(serializer.readValidated(serialized.bytes())).isNotNull();

        // Scope completion belongs to executeTopology, after localization. A per-file
        // provisional bundle has not reached that publication boundary.
        var runLevelBundle = execution.bundle();
        assertThat(runLevelBundle.coverage().conservationChecks().keySet())
                .containsExactlyInAnyOrderElementsOf(runLevelBundle.coverage().denominatorDefinitions().keySet());
        var runLevelSerialized = serializer.serialize(runLevelBundle);
        assertThat(serializer.readValidated(runLevelSerialized.bytes())).isNotNull();
        topology.oracleSnapshot().assertUnchanged();
    }

    @Test void unknownNormalizationObservationKindStillFailsClosed() throws Exception {
        var topology = new SyntheticFixtureLoader().loadTopology(B05, "semantically-resolved");

        assertThatThrownBy(() -> new SyntheticFixtureExecutor().executeTopologyWithProviderDecorator(topology,
                provider -> addingAnnotationObservationDrop(provider, "annotation-unknown")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unknown normalization coverage observation family: annotation-unknown");
        topology.oracleSnapshot().assertUnchanged();
    }

    @Test void allDroppedInvocationFamilyRetainsItsDenominatorAndValidatesWithoutInventingAFact()
            throws Exception {
        var topology = new SyntheticFixtureLoader().loadTopology(B05, "semantically-resolved");
        var execution = new SyntheticFixtureExecutor().executeTopologyWithProviderDecorator(topology,
                this::addingInvocationObservationDrop);

        var bundle = execution.bundle();
        assertThat(bundle.invocationSites()).isEmpty();
        assertThat(bundle.relations()).noneMatch(relation -> "INVOKES_DECLARED".equals(relation.kind()));
        assertThat(bundle.coverage().events()).filteredOn(event ->
                        event.candidate().dimension().name().equals("RELATION")
                                && event.candidate().kind().equals("relation.invocation"))
                .singleElement().satisfies(event -> {
                    assertThat(event.terminalState()).isEqualTo(TerminalState.DROPPED_EXPLICIT);
                    assertThat(event.causeCode()).isEqualTo("CONTROLLED_INVOCATION_DROP");
                });
        assertThat(bundle.coverage().denominatorDefinitions()).containsKey("relation.invocation");
        assertThat(bundle.coverage().conservationChecks())
                .containsEntry("relation.invocation", true);
        assertThat(bundle.coverage().denominatorDefinitions())
                .containsEntry("relation.invocation",
                        "one relation candidate per source invocation occurrence");
        assertThat(bundle.coverage().observedCandidates())
                .isEqualTo(bundle.coverage().terminalCandidates());

        var serializer = new BundleSerializer();
        var serialized = serializer.serialize(bundle);
        assertThat(serializer.readValidated(serialized.bytes())).isNotNull();
        topology.oracleSnapshot().assertUnchanged();
    }

    /** Uses only the public neutral provider/session boundary; no candidate adapter participates in the correction. */
    private ParserFrontendProvider addingAnnotationObservationDrop(ParserFrontendProvider delegate, String family) {
        return new ParserFrontendProvider() {
            @Override public FrontendDescriptor descriptor() { return delegate.descriptor(); }

            @Override public ParserFrontendSession open(FrontendRunContext context) {
                ParserFrontendSession session = delegate.open(context);
                return new ParserFrontendSession() {
                    @Override public FrontendDescriptor descriptor() { return session.descriptor(); }

                    @Override public <T> T withParsedUnit(
                            ParseRequest request, org.mono2micro.parser.frontend.ParsedUnitAction<T> action) {
                        return session.withParsedUnit(request, (unit, resolver) -> {
                            assertThat(unit.annotations()).isNotEmpty();
                            var drops = new ArrayList<>(unit.normalizationDrops());
                            drops.add(new NormalizationDrop(family,
                                    unit.sourceId() + "|controlled-annotation-drop",
                                    "CONTROLLED_NORMALIZATION_DROP"));
                            var nativeCounts = new HashMap<>(unit.nativeCandidateCounts());
                            if (family.equals("annotation"))
                                nativeCounts.compute("annotation", (ignored, count) -> count == null ? 1L : count + 1L);
                            ParsedUnit withDrop = new ParsedUnit(unit.sourceId(), unit.packageName(), unit.status(),
                                    unit.declarations(), unit.invocations(), unit.annotations(),
                                    unit.comments(), unit.diagnostics(), nativeCounts,
                                    drops, unit.lexicalFacts());
                            return action.apply(withDrop, resolver);
                        });
                    }

                    @Override public void close() { session.close(); }
                };
            }
        };
    }

    private ParserFrontendProvider addingInvocationObservationDrop(ParserFrontendProvider delegate) {
        return new ParserFrontendProvider() {
            @Override public FrontendDescriptor descriptor() { return delegate.descriptor(); }

            @Override public ParserFrontendSession open(FrontendRunContext context) {
                ParserFrontendSession session = delegate.open(context);
                return new ParserFrontendSession() {
                    @Override public FrontendDescriptor descriptor() { return session.descriptor(); }

                    @Override public <T> T withParsedUnit(
                            ParseRequest request, org.mono2micro.parser.frontend.ParsedUnitAction<T> action) {
                        return session.withParsedUnit(request, (unit, resolver) -> {
                            assertThat(unit.invocations()).isEmpty();
                            var drops = new ArrayList<>(unit.normalizationDrops());
                            drops.add(new NormalizationDrop("invocation",
                                    unit.sourceId() + "|controlled-invocation-drop",
                                    "CONTROLLED_INVOCATION_DROP"));
                            var nativeCounts = new HashMap<>(unit.nativeCandidateCounts());
                            nativeCounts.compute("invocation",
                                    (ignored, count) -> count == null ? 1L : count + 1L);
                            ParsedUnit withDrop = new ParsedUnit(unit.sourceId(), unit.packageName(), unit.status(),
                                    unit.declarations(), unit.invocations(), unit.annotations(),
                                    unit.comments(), unit.diagnostics(), nativeCounts,
                                    drops, unit.lexicalFacts());
                            return action.apply(withDrop, resolver);
                        });
                    }

                    @Override public void close() { session.close(); }
                };
            }
        };
    }
}
