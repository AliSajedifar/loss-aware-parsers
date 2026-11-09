package org.mono2micro.parser.identity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class IdentityKeyBuilders {
    private IdentityKeyBuilders() {}

    public static SemanticKey snapshot(String repositoryKey, String revision, String submoduleHash,
                                       String manifestHash) {
        return key(IdentityKind.SNAPSHOT, Map.of("repository", repositoryKey, "revision", revision,
                "submodules", submoduleHash, "manifest", manifestHash));
    }

    public static SemanticKey buildUnit(String snapshotKey, String buildSystem, String modulePath) {
        return key(IdentityKind.BUILD_UNIT, Map.of("snapshot", snapshotKey, "buildSystem", buildSystem,
                "modulePath", normalizePath(modulePath)));
    }

    public static SemanticKey buildModule(String buildUnitKey, String modulePath) {
        return key(IdentityKind.BUILD_MODULE, Map.of("unit", buildUnitKey,
                "modulePath", normalizePath(modulePath)));
    }

    public static SemanticKey sourceRoot(String buildUnitKey, String path, String role, String origin) {
        return key(IdentityKind.SOURCE_ROOT, Map.of("unit", buildUnitKey, "path", normalizePath(path),
                "role", role, "origin", origin));
    }

    public static SemanticKey sourceFile(String sourceRootKey, String repositoryRelativePath) {
        return key(IdentityKind.SOURCE_FILE, Map.of("root", sourceRootKey,
                "path", normalizePath(repositoryRelativePath)));
    }

    public static SemanticKey scopeDecision(String subjectId, String manifestHash, String inclusionState) {
        return key(IdentityKind.SCOPE_DECISION, Map.of("subject", subjectId, "manifest", manifestHash,
                "inclusion", inclusionState));
    }

    public static SemanticKey annotationFact(String fileKey, String targetKey, long startUtf8, long endUtf8,
                                             int ordinal) {
        return key(IdentityKind.ANNOTATION_FACT, Map.of("file", fileKey, "target", targetKey,
                "startUtf8", Long.toString(startUtf8), "endUtf8", Long.toString(endUtf8),
                "ordinal", Integer.toString(ordinal)));
    }

    public static SemanticKey commentFact(String fileKey, long startUtf8, long endUtf8, int ordinal) {
        return key(IdentityKind.COMMENT_FACT, Map.of("file", fileKey,
                "startUtf8", Long.toString(startUtf8), "endUtf8", Long.toString(endUtf8),
                "ordinal", Integer.toString(ordinal)));
    }

    public static SemanticKey packageKey(String buildUnitKey, String qualifiedName) {
        return key(IdentityKind.PACKAGE, Map.of("unit", buildUnitKey,
                "name", qualifiedName.isBlank() ? "<default-package>" : qualifiedName));
    }

    public static SemanticKey type(String fileKey, String packageName, String enclosingPath,
                                   String declarationKind, String simpleName) {
        return key(IdentityKind.TYPE, Map.of("file", fileKey, "package", packageName,
                "enclosing", enclosingPath, "declarationKind", declarationKind, "name", simpleName));
    }

    public static SemanticKey localType(String enclosingExecutableKey, String kind, long startUtf8,
                                        int ordinal, String optionalName) {
        return key(IdentityKind.TYPE, Map.of("enclosing", enclosingExecutableKey, "kind", kind,
                "startUtf8", Long.toString(startUtf8), "ordinal", Integer.toString(ordinal),
                "name", optionalName == null ? "" : optionalName));
    }

    public static SemanticKey executable(String ownerKey, String name, List<String> parameterTypeSyntax,
                                         int typeParameterCount, boolean varargs) {
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        values.put("owner", ownerKey);
        values.put("name", name);
        values.put("parameters", parameterTypeSyntax.stream().map(SourceTypeNormalizer::normalize)
                .toList().toString());
        values.put("typeParameterCount", Integer.toString(typeParameterCount));
        values.put("varargs", Boolean.toString(varargs));
        return key(IdentityKind.EXECUTABLE, values);
    }

    public static SemanticKey field(String ownerKey, String name) {
        return key(IdentityKind.FIELD, Map.of("owner", ownerKey, "name", name));
    }

    public static SemanticKey parameter(String executableKey, int ordinal) {
        return key(IdentityKind.PARAMETER, Map.of("executable", executableKey,
                "ordinal", Integer.toString(ordinal)));
    }

    public static SemanticKey initializer(String ownerKey, String kind, long startUtf8, int ordinal) {
        return key(IdentityKind.INITIALIZER, Map.of("owner", ownerKey, "kind", kind,
                "startUtf8", Long.toString(startUtf8), "ordinal", Integer.toString(ordinal)));
    }

    public static SemanticKey sourceSite(String fileKey, String containingKey, String kind,
                                         long startUtf8, long endUtf8, int ordinal) {
        return key(IdentityKind.SOURCE_SITE, Map.of("file", fileKey, "containing", containingKey,
                "kind", kind, "startUtf8", Long.toString(startUtf8), "endUtf8", Long.toString(endUtf8),
                "ordinal", Integer.toString(ordinal)));
    }

    public static SemanticKey unresolvedSymbol(String siteKey, String descriptor, String expectedKind) {
        return key(IdentityKind.UNRESOLVED_SYMBOL, Map.of("site", siteKey,
                "descriptor", SourceTypeNormalizer.normalize(descriptor), "expectedKind", expectedKind));
    }

    public static SemanticKey externalSymbol(String resolutionEnvironmentKey, String origin,
                                             String qualifiedBinaryName, String executableSignature) {
        return externalSymbol(origin, qualifiedBinaryName, executableSignature);
    }

    /** Environment-independent external identity required by ADR-0005. */
    public static SemanticKey externalSymbol(String origin, String qualifiedBinaryName,
                                             String executableSignature) {
        return key(IdentityKind.EXTERNAL_SYMBOL, Map.of(
                "origin", origin == null || origin.isBlank() ? "<unknown-origin>" : origin,
                "binaryName", qualifiedBinaryName,
                "signature", executableSignature == null ? "" : executableSignature));
    }

    public static SemanticKey lexicalFact(String fileKey, String targetKey, String role,
                                          long startUtf8, long endUtf8) {
        return key(IdentityKind.LEXICAL_FACT, Map.of(
                "endUtf8", Long.toString(endUtf8),
                "file", fileKey,
                "ordinal", "0",
                "role", role,
                "startUtf8", Long.toString(startUtf8),
                "target", targetKey));
    }

    public static String normalizePath(String path) {
        String value = path.replace('\\', '/');
        java.util.ArrayDeque<String> segments = new java.util.ArrayDeque<>();
        for (String segment : value.split("/")) {
            if (segment.isEmpty() || segment.equals(".")) continue;
            if (segment.equals("..")) throw new IllegalArgumentException("Parent path segments are prohibited: " + path);
            segments.add(segment);
        }
        return String.join("/", segments);
    }

    private static SemanticKey key(IdentityKind kind, Map<String, String> ingredients) {
        return SemanticKey.of(kind, ingredients);
    }
}
