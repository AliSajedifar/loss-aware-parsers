// Modified for GoParser: use native Go identity prefixes.
// Historical donor origin and original hash: docs/donor-sources.json.
package org.mono2micro.parser.identity;

public enum IdentityKind {
    PACKAGE("go-package"), FILE("go-file"), DECLARATION("go-decl"),
    OCCURRENCE("go-occurrence"), DIAGNOSTIC("go-diagnostic"), RELATION("go-relation");

    private final String prefix;

    IdentityKind(String prefix) { this.prefix = prefix; }

    public String prefix() { return prefix; }
}
