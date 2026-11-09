package org.mono2micro.parser.frontend;

import java.util.List;
import java.util.Set;
import org.mono2micro.parser.source.SourceSpan;

/** A Java declaration/detail fact that cannot be represented safely by Schema 2.1. */
public record JavaDeclarationSemanticsCandidate(
        long token, Long baseDeclarationToken, Long ownerDeclarationToken, String kind, String name,
        String declaredTypeSyntax, String returnTypeSyntax, SourceSpan returnTypeSpan,
        String visibility, List<String> modifiers, SourceSpan declarationSpan, SourceSpan nameSpan,
        boolean implicit, int sourceOrderOrdinal, String exactBindingAlias, String typeParameterErasure) {
    public JavaDeclarationSemanticsCandidate(long token, Long baseDeclarationToken,
            Long ownerDeclarationToken, String kind, String name, String declaredTypeSyntax,
            String returnTypeSyntax, SourceSpan returnTypeSpan, String visibility,
            List<String> modifiers, SourceSpan declarationSpan, SourceSpan nameSpan,
            boolean implicit, int sourceOrderOrdinal) {
        this(token, baseDeclarationToken, ownerDeclarationToken, kind, name, declaredTypeSyntax,
                returnTypeSyntax, returnTypeSpan, visibility, modifiers, declarationSpan,
                nameSpan, implicit, sourceOrderOrdinal, null, null);
    }
    private static final Set<String> KINDS = Set.of("TYPE_DETAIL", "EXECUTABLE_DETAIL", "FIELD_DETAIL",
            "PARAMETER", "INITIALIZER", "RECORD_COMPONENT", "LOCAL", "PACKAGE", "TYPE_USE", "TYPE_PARAMETER");

    public JavaDeclarationSemanticsCandidate {
        if (!"TYPE_PARAMETER".equals(kind) && (exactBindingAlias != null || typeParameterErasure != null))
            throw new IllegalArgumentException("Type-parameter evidence on another declaration kind");
        if (token < 0 || !KINDS.contains(kind) || name == null || name.isBlank())
            throw new IllegalArgumentException("Invalid Java semantics declaration candidate");
        if (visibility == null || visibility.isBlank()) visibility = "PACKAGE_PRIVATE";
        modifiers = modifiers == null ? List.of() : modifiers.stream().distinct().sorted().toList();
        if (sourceOrderOrdinal < 0) throw new IllegalArgumentException("sourceOrderOrdinal must be non-negative");
        if (!implicit && declarationSpan == null)
            throw new IllegalArgumentException("Explicit Java semantics declaration requires a span");
        if (implicit && declarationSpan != null)
            throw new IllegalArgumentException("Implicit Java semantics declaration cannot claim a span");
        if (nameSpan != null && declarationSpan != null
                && (nameSpan.startUtf8Byte() < declarationSpan.startUtf8Byte()
                || nameSpan.endUtf8Byte() > declarationSpan.endUtf8Byte()))
            throw new IllegalArgumentException("Name span must be inside declaration span");
        if ((returnTypeSyntax == null) != (returnTypeSpan == null))
            throw new IllegalArgumentException("Return-type syntax and source span must be paired");
        if (returnTypeSpan != null && (declarationSpan == null
                || !returnTypeSpan.fileId().equals(declarationSpan.fileId())
                || returnTypeSpan.startUtf8Byte() < declarationSpan.startUtf8Byte()
                || returnTypeSpan.endUtf8Byte() > declarationSpan.endUtf8Byte()
                || (nameSpan != null && returnTypeSpan.endUtf8Byte() > nameSpan.startUtf8Byte())))
            throw new IllegalArgumentException(
                    "Return-type span must precede the executable name inside its declaration");
    }
}
