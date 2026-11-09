package org.mono2micro.parser.scope;

public enum SourceRole {
    PRODUCTION,
    TEST,
    GENERATED,
    EXAMPLE,
    VENDORED,
    SHARED_LIBRARY,
    INFRASTRUCTURE_PLATFORM,
    INACTIVE_OPTIONAL,
    UNKNOWN
}
