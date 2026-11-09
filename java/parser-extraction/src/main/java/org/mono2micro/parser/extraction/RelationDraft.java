package org.mono2micro.parser.extraction;

import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.frontend.InvocationKind;
import org.mono2micro.parser.source.SourceSpan;

public record RelationDraft(long token, long callerToken, InvocationKind kind, String exactKind,
                            String lexicalDescriptor,
                            String lexicalName, SourceSpan span, SourceSpan receiverSpan, int argumentCount,
                            ResolutionResult<SymbolReference> declaredTarget) { }
