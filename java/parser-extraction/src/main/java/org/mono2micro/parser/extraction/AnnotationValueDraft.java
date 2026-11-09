package org.mono2micro.parser.extraction;

import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;

public record AnnotationValueDraft(String memberName, String valueKind, String rawExpression,
                                   NormalizedAnnotationValueDraft normalizedValue, String origin,
                                   ResolutionResult<SymbolReference> resolution) { }
