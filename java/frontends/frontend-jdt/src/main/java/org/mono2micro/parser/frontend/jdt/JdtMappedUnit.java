package org.mono2micro.parser.frontend.jdt;

import java.util.Map;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.ParsedUnit;

record JdtMappedUnit(ParsedUnit unit, Map<Long, ResolutionResult<SymbolReference>> resolutions,
                     Map<String, String> declarationDescriptors) {
    JdtMappedUnit {
        resolutions = Map.copyOf(resolutions);
        declarationDescriptors = Map.copyOf(declarationDescriptors);
    }
}
