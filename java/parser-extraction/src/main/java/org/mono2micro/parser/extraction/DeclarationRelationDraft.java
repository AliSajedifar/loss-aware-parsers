package org.mono2micro.parser.extraction;

/** One lexical containment/declaration occurrence observed before representation assembly. */
public record DeclarationRelationDraft(long declarationToken, Long ownerToken, String relationKind) {
    public DeclarationRelationDraft {
        if (declarationToken < 0) throw new IllegalArgumentException("declarationToken must be non-negative");
        if (!java.util.Set.of("DECLARES_TYPE", "DECLARES_EXECUTABLE", "DECLARES_FIELD").contains(relationKind))
            throw new IllegalArgumentException("Unsupported P0 declaration relation: " + relationKind);
    }
}
