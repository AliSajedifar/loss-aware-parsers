package org.mono2micro.parser.extraction;

import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.source.SourceSpan;

public record FieldDraft(long token, long ownerToken, String name, int ordinal,
                         String declaredTypeSyntax, SourceSpan span, String provenance,
                         ResolutionResult<SymbolReference> declaredType) { }
