package org.jsparser.identity;

public enum IdentityKind {
    ANALYSIS("analysis"),
    SNAPSHOT("snapshot"),
    BUILD_UNIT("unit"),
    SOURCE_ROOT("root"),
    SOURCE_FILE("file"),
    PROGRAM("program"),
    SCOPE("scope"),
    TYPE("type"),
    EXECUTABLE("exec"),
    FIELD("field"),
    PARAMETER("parameter"),
    INITIALIZER("initializer"),
    OBJECT("object"),
    BINDING("binding"),
    CONTEXT("context"),
    REGION("region"),
    SYNTAX_PROFILE("syntax-profile"),
    RESOLVER_PROFILE("resolver-profile"),
    MEMBERSHIP("membership"),
    DECLARATION("declaration"),
    PATTERN("pattern"),
    REFERENCE("reference"),
    CAPTURE("capture"),
    SEQUENCE("sequence"),
    PROPERTY("property"),
    ARRAY_ELEMENT("array-element"),
    MODULE_OCCURRENCE("module-occurrence"),
    LITERAL("literal"),
    EVIDENCE("evidence"),
    CANDIDATE("candidate"),
    SOURCE_MAP("source-map"),
    PARSE_UNIT("parse-unit"),
    DEPENDENCY("dependency"),
    EXCLUDED_SYMBOL("excluded-symbol"),
    SCOPE_DECISION("scope-decision"),
    INVOCATION_SITE("invocation"),
    EXTERNAL_SYMBOL("external"),
    DIAGNOSTIC("diagnostic"),
    RELATION("relation"),
    LEXICAL_FACT("lexical"),
    COMMENT_FACT("comment"),
    EXTENSION("extension");

    private final String prefix;

    IdentityKind(String prefix) { this.prefix = prefix; }

    public String prefix() { return prefix; }
}
