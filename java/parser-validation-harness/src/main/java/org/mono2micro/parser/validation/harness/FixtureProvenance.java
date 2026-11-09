package org.mono2micro.parser.validation.harness;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.SemanticKey;
import org.mono2micro.parser.scope.ScopeInclusion;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.scope.ScopeRule;
import org.mono2micro.parser.scope.SourceRole;

/**
 * The single definition of how controlled fixture inputs become snapshot/unit/root/file provenance
 * and a scope manifest. The loader and the executor both call these methods so the two cannot drift
 * into computing different identities for the same fixture.
 */
final class FixtureProvenance {
    static final String SCOPE_REASON = "CONTROLLED_SYNTHETIC_FIXTURE";

    private FixtureProvenance() { }

    static String submoduleHash() { return Hashing.sha256Hex("fixture-no-submodules"); }

    /**
     * Content-manifest hash over the fixture's controlled source files.
     *
     * <p>A single-source fixture keeps the original {@code fixtureId + "\n" + contentHash} form. That
     * form carries no path, so it cannot describe a multi-file topology; multi-source fixtures hash a
     * path-qualified manifest instead. The branch is deliberate: it keeps every byte-frozen
     * single-source fixture identical while giving multi-unit fixtures a well-defined manifest.
     */
    static String contentManifestHash(String fixtureId, List<SourceEntry> sources) {
        if (sources.isEmpty()) throw new IllegalArgumentException("A fixture needs at least one source file");
        if (sources.size() == 1) return Hashing.sha256Hex(fixtureId + "\n" + sources.getFirst().contentHash());
        TreeMap<String, String> manifest = new TreeMap<>();
        for (SourceEntry entry : sources) {
            if (manifest.put(entry.relativePath(), entry.contentHash()) != null)
                throw new IllegalArgumentException("Duplicate fixture source path: " + entry.relativePath());
        }
        StringBuilder input = new StringBuilder(fixtureId);
        manifest.forEach((path, hash) -> input.append('\n').append(path).append('=').append(hash));
        return Hashing.sha256Hex(input.toString());
    }

    static SemanticKey snapshotKey(String fixtureId, String fixtureVersion, String contentManifestHash) {
        return IdentityKeyBuilders.snapshot(repositoryKey(fixtureId), revision(fixtureVersion),
                submoduleHash(), contentManifestHash);
    }

    static String repositoryKey(String fixtureId) { return "synthetic-fixture:" + fixtureId; }

    static String revision(String fixtureVersion) { return "fixture-version:" + fixtureVersion; }

    /**
     * The scope manifest for a run, built from the source roots that the variant actually places in
     * the analysis universe. Passing exactly one included root reproduces the single-root manifest of
     * a single-unit fixture; passing every active and excluded root describes a multi-unit topology.
     * Frozen Stage 3 authority represents a MISSING build unit's declared roots as unresolved.
     */
    static ScopeManifest scopeManifest(List<ScopeRoot> roots) {
        List<ScopeRule> rules = new ArrayList<>();
        for (ScopeRoot root : roots) rules.add(new ScopeRule(root.path(), root.inclusion(), root.role(), SCOPE_REASON));
        if (rules.isEmpty()) throw new IllegalArgumentException("A scope manifest needs at least one rule");
        return new ScopeManifest("1.0", rules);
    }

    record SourceEntry(String relativePath, String contentHash) { }

    record ScopeRoot(String path, ScopeInclusion inclusion, SourceRole role) { }
}
