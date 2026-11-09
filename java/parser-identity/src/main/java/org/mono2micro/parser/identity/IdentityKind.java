package org.mono2micro.parser.identity;

public enum IdentityKind {
    REPOSITORY("repo"), SNAPSHOT("snapshot"), BUILD_UNIT("unit"), BUILD_MODULE("module"),
    SOURCE_ROOT("root"),
    SCOPE_DECISION("scope-decision"),
    SOURCE_FILE("file"), PACKAGE("package"), TYPE("type"), EXECUTABLE("exec"),
    FIELD("field"), PARAMETER("parameter"), INITIALIZER("initializer"),
    SOURCE_SITE("site"), INVOCATION_SITE("invocation"), EXTERNAL_SYMBOL("external"),
    UNRESOLVED_SYMBOL("unresolved"), DIAGNOSTIC("diagnostic"), RELATION("relation"),
    ANNOTATION_FACT("annotation"), LEXICAL_FACT("lexical"), COMMENT_FACT("comment"),
    RECORD_COMPONENT("record-component"), LOCAL_DECLARATION("local"), TYPE_USE("type-use"),
    EXTENSION("extension");

    private final String prefix;

    IdentityKind(String prefix) { this.prefix = prefix; }

    public String prefix() { return prefix; }
}
