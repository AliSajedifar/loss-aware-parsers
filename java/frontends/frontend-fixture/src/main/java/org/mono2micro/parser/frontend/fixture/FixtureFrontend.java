package org.mono2micro.parser.frontend.fixture;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.frontend.FrontendDescriptor;
import org.mono2micro.parser.frontend.ParseRequest;
import org.mono2micro.parser.frontend.ParsedUnitAction;
import org.mono2micro.parser.frontend.ParserFrontendSession;
import org.mono2micro.parser.frontend.ResolutionQuery;
import org.mono2micro.parser.frontend.SemanticResolver;

public final class FixtureFrontend implements ParserFrontendSession {
    private final Map<String, FixtureDefinition> fixtures;
    private final FrontendDescriptor descriptor;
    private final AtomicBoolean closed = new AtomicBoolean();

    FixtureFrontend(Map<String, FixtureDefinition> fixtures, FrontendDescriptor descriptor) {
        this.fixtures = Map.copyOf(Objects.requireNonNull(fixtures, "fixtures"));
        this.descriptor = Objects.requireNonNull(descriptor, "descriptor");
    }

    @Override public FrontendDescriptor descriptor() {
        return descriptor;
    }

    @Override public <T> T withParsedUnit(ParseRequest request, ParsedUnitAction<T> action) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(action, "action");
        if (closed.get()) throw new IllegalStateException("Fixture frontend session is closed");
        FixtureDefinition fixture = fixtures.get(request.source().fileId());
        if (fixture == null) throw new IllegalArgumentException("No fixture definition for requested source");
        if (!request.source().fileId().equals(fixture.parsedUnit().sourceId()))
            throw new IllegalArgumentException("Fixture source does not match request");
        AtomicBoolean active = new AtomicBoolean(true);
        SemanticResolver resolver = query -> {
            if (!active.get()) throw new IllegalStateException("SemanticResolver escaped its parsed-unit callback");
            return fixture.resolutions().getOrDefault(query.candidateToken(),
                    ResolutionResult.notAttempted("FIXTURE_NO_RESOLUTION"));
        };
        try {
            return action.apply(fixture.parsedUnit(), resolver);
        } finally {
            active.set(false);
        }
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true))
            throw new IllegalStateException("Fixture frontend session was already closed");
    }
}
