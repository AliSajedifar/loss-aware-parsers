package org.mono2micro.parser.frontend;

import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;

public interface SemanticResolver {
    ResolutionResult<SymbolReference> resolve(ResolutionQuery query);
}
