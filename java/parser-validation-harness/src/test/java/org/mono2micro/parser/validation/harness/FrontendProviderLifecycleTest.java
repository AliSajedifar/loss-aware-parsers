package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.frontend.FrontendDescriptor;
import org.mono2micro.parser.frontend.FrontendRunContext;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.frontend.ParsedUnitAction;
import org.mono2micro.parser.frontend.ParserFrontendProvider;
import org.mono2micro.parser.frontend.ParserFrontendSession;

class FrontendProviderLifecycleTest {
    private final Path fixture = Path.of("..", "fixtures", "B01-incomplete-classpath")
            .toAbsolutePath().normalize();

    @Test void injectedProviderIsOpenedOnceReusedAcrossFilesAndClosedOnce() throws Exception {
        LoadedFixtureTopology topology = new SyntheticFixtureLoader().loadTopology(fixture, "baseline");
        var provider = new AtomicReference<TrackingProvider>();

        FixtureTopologyExecution result = new SyntheticFixtureExecutor().executeTopologyWithProviderDecorator(
                topology, delegate -> {
                    var tracking = new TrackingProvider(delegate);
                    provider.set(tracking);
                    return tracking;
                });

        assertThat(result.files()).hasSize(2);
        assertThat(provider.get().opens).hasValue(1);
        assertThat(provider.get().parses).hasValue(2);
        assertThat(provider.get().closes).hasValue(1);
    }

    @Test void fixtureFrontendUsesTheSameDefaultProviderExecutionPath() throws Exception {
        LoadedFixtureTopology topology = new SyntheticFixtureLoader().loadTopology(fixture, "baseline");
        var first = new SyntheticFixtureExecutor().executeTopology(topology).bundle();
        var second = new SyntheticFixtureExecutor().executeTopologyWithProviderDecorator(
                topology, provider -> provider).bundle();

        assertThat(second.analysis().analysisId()).isEqualTo(first.analysis().analysisId());
        assertThat(second.entities()).isEqualTo(first.entities());
        assertThat(second.relations()).isEqualTo(first.relations());
    }

    @Test void executorNoLongerConstructsFixtureFrontendDirectly() throws Exception {
        String source = Files.readString(Path.of("src", "main", "java", "org", "mono2micro", "parser",
                "validation", "harness", "SyntheticFixtureExecutor.java"));
        assertThat(source).doesNotContain("new FixtureFrontend(");
        assertThat(source).contains("provider.open(runContext)");
    }

    @Test void injectedProviderClosureCannotConsumeFixtureFrontendSymbols() throws Exception {
        var topology = new SyntheticFixtureLoader().loadTopology(fixture, "baseline");
        var provider = new AtomicReference<ParserFrontendProvider>();
        new SyntheticFixtureExecutor().executeTopologyWithProviderDecorator(topology, value -> {
            provider.set(value);
            return value;
        });
        // This provider has matching declaration names but supplies no declaration aliases.
        // Injected observations must not be corrected using the fixture's private symbol index.
        var isolated = new SyntheticFixtureExecutor().executeTopology(topology, provider.get()).bundle();
        assertThat(isolated.fields()).singleElement().satisfies(field ->
                assertThat(field.declaredType().status()).isEqualTo(
                        org.mono2micro.parser.contract.resolution.ResolutionStatus.RESOLVED_EXTERNAL));
        var registered = new ResolutionCompatibilityFixtureV1().executeTopology(topology).bundle();
        assertThat(registered.fields()).singleElement().satisfies(field ->
                assertThat(field.declaredType().status()).isEqualTo(
                        org.mono2micro.parser.contract.resolution.ResolutionStatus.RESOLVED_LOCAL));
        assertThat(isolated.entities()).isEqualTo(registered.entities());
        topology.oracleSnapshot().assertUnchanged();
    }

    private static final class TrackingProvider implements ParserFrontendProvider {
        private final ParserFrontendProvider delegate;
        private final AtomicInteger opens = new AtomicInteger();
        private final AtomicInteger parses = new AtomicInteger();
        private final AtomicInteger closes = new AtomicInteger();

        private TrackingProvider(ParserFrontendProvider delegate) {
            this.delegate = delegate;
        }

        @Override public FrontendDescriptor descriptor() {
            return delegate.descriptor();
        }

        @Override public ParserFrontendSession open(FrontendRunContext context) {
            opens.incrementAndGet();
            ParserFrontendSession session = delegate.open(context);
            return new ParserFrontendSession() {
                @Override public FrontendDescriptor descriptor() { return session.descriptor(); }
                @Override public <T> T withParsedUnit(ParseRequest request, ParsedUnitAction<T> action) {
                    parses.incrementAndGet();
                    return session.withParsedUnit(request, action);
                }
                @Override public void close() {
                    closes.incrementAndGet();
                    session.close();
                }
            };
        }
    }
}
