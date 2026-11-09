package org.mono2micro.parser.intake;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.source.SourceDocument;

final class SourceInventoryBuilder {
    Result build(Path repository, RepositorySnapshotManifest snapshot, SourceScope scope,
                 String buildUnitId, Map<String, String> sourceRootIds) throws IOException {
        Path realRepository = repository.toRealPath();
        Set<String> tracked = snapshot.entries().stream().map(RepositoryContentEntry::path)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        Set<String> selected = new HashSet<>();
        List<SourceInventoryEntry> entries = new ArrayList<>();
        List<IntakeSource> sources = new ArrayList<>();
        List<JavaPathScopeEntry> scopeEntries = new ArrayList<>();
        IdentityService identities = new IdentityService();

        List<String> discovered = snapshot.entries().stream().map(RepositoryContentEntry::path)
                .filter(path -> path.endsWith(".java")).sorted().toList();
        for (String relative : discovered) {
            SourceRootSpec root = owningRoot(relative, scope.includedRoots());
            JavaPathScopeTerminal terminal = classify(relative, root, scope.excludedPaths());
            scopeEntries.add(new JavaPathScopeEntry(relative, terminal, basis(relative, root, scope.excludedPaths())));
            if (terminal != JavaPathScopeTerminal.ADMITTED_PRODUCTION) continue;
            if (relative.equals("module-info.java") || relative.endsWith("/module-info.java"))
                throw new IllegalArgumentException("JPMS_NOT_SUPPORTED_BY_PROFILE: " + relative);
            if (root == null) throw new IllegalStateException("Admitted Java path has no authority root: " + relative);
            String rootId = sourceRootIds.get(root.path());
            if (rootId == null) throw new IllegalArgumentException("Missing source-root identity: " + root.path());
            Path file = repository.resolve(relative.replace('/', java.io.File.separatorChar)).normalize();
            if (!selected.add(relative)) throw new IllegalArgumentException("Source selected twice: " + relative);
            if (!tracked.contains(relative) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                throw new IllegalArgumentException("Source is not a sealed regular file: " + relative);
            if (!file.toRealPath().startsWith(realRepository))
                throw new IllegalArgumentException("Source symlink escapes checkout: " + relative);
            byte[] bytes = Files.readAllBytes(file);
            var key = IdentityKeyBuilders.sourceFile(rootId, relative);
            String sourceId = identities.register(key, relative).value();
            SourceDocument document = SourceDocument.decode(sourceId, bytes, scope.encoding());
            entries.add(new SourceInventoryEntry(sourceId, relative, root.path(), root.role(),
                    document.originalCharset().name(), bytes.length, document.contentHash()));
            sources.add(new IntakeSource(relative, buildUnitId, rootId, document));
        }
        if (entries.isEmpty()) throw new IllegalArgumentException("No Java sources selected by authority scope");
        entries = entries.stream().sorted().toList();
        JavaPathScopeLedger scopeLedger = JavaPathScopeLedger.of(scopeEntries);
        if (scopeLedger.admittedProductionCount() != entries.size())
            throw new IllegalStateException("Admitted scope count differs from source inventory");
        return new Result(new SourceInventoryManifest(SourceInventoryManifest.calculateHash(entries), entries),
                sources.stream().sorted().toList(), scopeLedger);
    }

    private String relative(Path repository, Path path) {
        return IntakePaths.requireRelative(repository.relativize(path).toString(), "source path");
    }

    private boolean excluded(String path, List<String> excludedPaths) {
        return excludedPaths.stream().anyMatch(excluded -> path.equals(excluded) || path.startsWith(excluded + "/"));
    }

    private SourceRootSpec owningRoot(String path, List<SourceRootSpec> roots) {
        return roots.stream().filter(root -> root.path().equals(".") || path.equals(root.path())
                        || path.startsWith(root.path() + "/"))
                .max(java.util.Comparator.comparingInt(root -> root.path().length())).orElse(null);
    }

    private JavaPathScopeTerminal classify(String path, SourceRootSpec root, List<String> exclusions) {
        if (excluded(path, exclusions)) return excludedTerminal(path);
        if (root == null) return excludedTerminal(path);
        return switch (root.role()) {
            case PRODUCTION -> JavaPathScopeTerminal.ADMITTED_PRODUCTION;
            case TEST -> JavaPathScopeTerminal.EXCLUDED_TEST;
            case GENERATED -> JavaPathScopeTerminal.EXCLUDED_GENERATED;
            case INFRASTRUCTURE_PLATFORM -> JavaPathScopeTerminal.EXCLUDED_OPERATIONAL;
            case INACTIVE_OPTIONAL -> JavaPathScopeTerminal.EXCLUDED_DORMANT;
            case SHARED_LIBRARY -> JavaPathScopeTerminal.RESOLUTION_ONLY;
            case EXAMPLE, VENDORED -> JavaPathScopeTerminal.EXCLUDED_SHARED_OR_AUXILIARY;
            case UNKNOWN -> JavaPathScopeTerminal.SCOPE_UNRESOLVED;
        };
    }

    private JavaPathScopeTerminal excludedTerminal(String path) {
        String value = "/" + path.toLowerCase(java.util.Locale.ROOT) + "/";
        if (value.contains("/src/test/") || value.contains("/test/") || value.contains("/tests/"))
            return JavaPathScopeTerminal.EXCLUDED_TEST;
        if (value.contains("/generated/") || value.contains("/target/") || value.contains("/build/"))
            return JavaPathScopeTerminal.EXCLUDED_GENERATED;
        if (value.contains("/ops/") || value.contains("/operational/") || value.contains("/infrastructure/"))
            return JavaPathScopeTerminal.EXCLUDED_OPERATIONAL;
        if (value.contains("/dormant/") || value.contains("/inactive/") || value.contains("/archive/"))
            return JavaPathScopeTerminal.EXCLUDED_DORMANT;
        if (value.contains("/example/") || value.contains("/examples/") || value.contains("/sample/")
                || value.contains("/samples/") || value.contains("/vendor/") || value.contains("/shared/"))
            return JavaPathScopeTerminal.EXCLUDED_SHARED_OR_AUXILIARY;
        return JavaPathScopeTerminal.UNSUPPORTED_SOURCE_ROLE;
    }

    private String basis(String path, SourceRootSpec root, List<String> exclusions) {
        if (excluded(path, exclusions)) return "authority-excluded-path";
        return root == null ? "git-discovery-outside-authority-roots"
                : "authority-root:" + root.path() + ":" + root.role();
    }

    record Result(SourceInventoryManifest manifest, List<IntakeSource> sources,
                  JavaPathScopeLedger scopeLedger) { }
}
