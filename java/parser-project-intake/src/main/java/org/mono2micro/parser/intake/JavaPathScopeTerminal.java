package org.mono2micro.parser.intake;

/** One and only one disposition for every Git-discovered Java path in the validated profile. */
public enum JavaPathScopeTerminal {
    ADMITTED_PRODUCTION,
    EXCLUDED_TEST,
    EXCLUDED_GENERATED,
    EXCLUDED_OPERATIONAL,
    EXCLUDED_DORMANT,
    EXCLUDED_SHARED_OR_AUXILIARY,
    RESOLUTION_ONLY,
    UNSUPPORTED_SOURCE_ROLE,
    SCOPE_UNRESOLVED
}
