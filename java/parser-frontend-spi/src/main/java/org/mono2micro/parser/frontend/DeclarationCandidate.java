package org.mono2micro.parser.frontend;

import java.util.List;
import java.util.Objects;
import org.mono2micro.parser.source.SourceSpan;

public record DeclarationCandidate(long token, DeclarationKind kind, String simpleName,
                                   Long ownerToken, List<String> parameterTypes, int typeParameterCount,
                                   boolean varargs, SourceSpan span, SourceSpan bodySpan, String provenance,
                                   String nestingKind, boolean implicit, int sourceOrderOrdinal,
                                   String declaredTypeSyntax, List<String> recordComponentTypes) {
    public DeclarationCandidate(long token, DeclarationKind kind, String simpleName,
                                Long ownerToken, List<String> parameterTypes, int typeParameterCount,
                                boolean varargs, SourceSpan span, SourceSpan bodySpan, String provenance,
                                String nestingKind, boolean implicit, int sourceOrderOrdinal,
                                String declaredTypeSyntax) {
        this(token, kind, simpleName, ownerToken, parameterTypes, typeParameterCount, varargs, span,
                bodySpan, provenance, nestingKind, implicit, sourceOrderOrdinal, declaredTypeSyntax, List.of());
    }
    public DeclarationCandidate(long token, DeclarationKind kind, String simpleName,
                                Long ownerToken, List<String> parameterTypes, int typeParameterCount,
                                boolean varargs, SourceSpan span, String provenance) {
        this(token, kind, simpleName, ownerToken, parameterTypes, typeParameterCount, varargs, span,
                null, provenance, defaultNesting(kind, ownerToken), false, 0, null, List.of());
    }

    public DeclarationCandidate(long token, DeclarationKind kind, String simpleName,
                                Long ownerToken, List<String> parameterTypes, int typeParameterCount,
                                boolean varargs, SourceSpan span, String provenance,
                                String nestingKind, boolean implicit) {
        this(token, kind, simpleName, ownerToken, parameterTypes, typeParameterCount, varargs, span,
                null, provenance, nestingKind, implicit, 0, null, List.of());
    }

    public DeclarationCandidate {
        if (token < 0) throw new IllegalArgumentException("token must be non-negative");
        Objects.requireNonNull(kind, "kind");
        if (simpleName == null || simpleName.isBlank()) throw new IllegalArgumentException("simpleName is required");
        parameterTypes = List.copyOf(parameterTypes);
        recordComponentTypes = List.copyOf(recordComponentTypes);
        provenance = provenance == null ? "SOURCE" : provenance;
        nestingKind = Objects.requireNonNull(nestingKind, "nestingKind");
        if (!implicit && span == null) throw new IllegalArgumentException("Explicit declarations require a span");
        if (implicit && span != null) throw new IllegalArgumentException("Implicit declarations cannot claim a span");
        if (sourceOrderOrdinal < 0) throw new IllegalArgumentException("sourceOrderOrdinal must be non-negative");
        if (bodySpan != null && (span == null || !bodySpan.fileId().equals(span.fileId())
                || bodySpan.startUtf8Byte() < span.startUtf8Byte()
                || bodySpan.endUtf8Byte() > span.endUtf8Byte())) {
            throw new IllegalArgumentException("bodySpan must be contained by declaration span");
        }
        if (kind == DeclarationKind.FIELD && (declaredTypeSyntax == null || declaredTypeSyntax.isBlank())) {
            throw new IllegalArgumentException("FIELD requires declaredTypeSyntax");
        }
        if (kind != DeclarationKind.RECORD && !recordComponentTypes.isEmpty())
            throw new IllegalArgumentException("Only RECORD may declare recordComponentTypes");
    }

    private static String defaultNesting(DeclarationKind kind, Long ownerToken) {
        return switch (kind) {
            case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION -> ownerToken == null ? "TOP_LEVEL" : "MEMBER";
            case METHOD, CONSTRUCTOR, FIELD -> "NOT_APPLICABLE";
        };
    }
}
