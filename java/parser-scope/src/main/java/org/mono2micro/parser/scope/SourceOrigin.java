package org.mono2micro.parser.scope;

public enum SourceOrigin {
    DECLARED_BUILD,
    DISCOVERED,
    HANDWRITTEN,
    COMMITTED_GENERATED,
    BUILD_GENERATED,
    GENERATED,
    VENDORED,
    MANIFEST
}
