package org.mono2micro.parser.frontend.fixture;

import java.util.Map;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.ParsedUnit;

public record FixtureDefinition(ParsedUnit parsedUnit,
                                Map<Long, ResolutionResult<SymbolReference>> resolutions) {
    public FixtureDefinition {
        resolutions = Map.copyOf(resolutions);
    }
}
