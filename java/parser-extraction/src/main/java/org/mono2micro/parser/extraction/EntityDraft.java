package org.mono2micro.parser.extraction;

import java.util.List;
import org.mono2micro.parser.frontend.DeclarationKind;
import org.mono2micro.parser.source.SourceSpan;

public record EntityDraft(long token, DeclarationKind kind, String simpleName, Long ownerToken,
                          List<String> parameterTypes, int typeParameterCount, boolean varargs,
                          SourceSpan span, SourceSpan bodySpan, String provenance, String nestingKind,
                          boolean implicit, int sourceOrderOrdinal, String declaredTypeSyntax) {
    public EntityDraft { parameterTypes = List.copyOf(parameterTypes); }
}
