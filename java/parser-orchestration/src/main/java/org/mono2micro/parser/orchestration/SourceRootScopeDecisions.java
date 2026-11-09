package org.mono2micro.parser.orchestration;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.representation.ScopeDecisionRecord;
import org.mono2micro.parser.scope.ScopeManifest;
import org.mono2micro.parser.scope.ScopeResolver;
import org.mono2micro.parser.scope.SourceOrigin;

/** Completes declared root metadata at a run assembly boundary, never inside a validator. */
public final class SourceRootScopeDecisions {
    private SourceRootScopeDecisions() { }

    /**
     * The caller owns the root inventory, component roles and scope policy. No inclusion decision
     * is inferred from emitted files or targets. Provisional per-file bundles remain provisional.
     */
    public static RepresentationBundle complete(RepresentationBundle input, ScopeManifest scope,
                                                Map<String, String> declaredComponentRoles) {
        if (!input.analysis().scopeManifestHash().equals(scope.checksum()))
            throw new IllegalArgumentException("Root scope policy differs from the analysis manifest");
        var roots = new HashSet<String>();
        input.sourceRoots().forEach(root -> {
            if (!roots.add(root.id())) throw new IllegalArgumentException("Duplicate source root: " + root.id());
        });
        if (!declaredComponentRoles.keySet().equals(roots))
            throw new IllegalArgumentException("Declared component roles must cover the exact root inventory");
        var existing = input.scopeDecisions().stream()
                .filter(value -> "SOURCE_ROOT".equals(value.subjectKind()))
                .collect(java.util.stream.Collectors.groupingBy(ScopeDecisionRecord::subjectId));
        if (!roots.containsAll(existing.keySet()))
            throw new IllegalArgumentException("Scope decision names an undeclared source root");
        var decisions = new ArrayList<>(input.scopeDecisions());
        IdentityService identities = new IdentityService();
        input.sourceRoots().forEach(root -> {
            var resolved = new ScopeResolver().resolve(root.path(), scope, SourceOrigin.valueOf(root.origin()));
            if (!root.inclusionState().equals(resolved.inclusion().name())
                    || !root.sourceSetRole().equals(resolved.role().name())
                    || !root.origin().equals(resolved.origin().name()))
                throw new IllegalArgumentException("SourceRoot disagrees with the active scope manifest: " + root.id());
            String componentRole = declaredComponentRoles.get(root.id());
            if (componentRole == null || componentRole.isBlank())
                throw new IllegalArgumentException("SourceRoot has no declared component role: " + root.id());
            var key = IdentityKeyBuilders.scopeDecision(root.id(), scope.checksum(), root.inclusionState());
            var expected = new ScopeDecisionRecord(identities.idFor(key).value(), key.canonicalString(),
                    root.id(), "SOURCE_ROOT", root.path(), root.inclusionState(), root.sourceSetRole(),
                    root.origin(), componentRole, resolved.reason(),
                    List.of("scope-manifest:" + scope.checksum()), List.of("JPR-SCOPE-001", "JPR-SCOPE-002"));
            var retained = existing.getOrDefault(root.id(), List.of());
            if (retained.size() > 1)
                throw new IllegalArgumentException("SourceRoot has multiple run-level scope decisions: " + root.id());
            if (retained.isEmpty()) decisions.add(expected);
            else if (!retained.getFirst().equals(expected))
                throw new IllegalArgumentException("SourceRoot scope decision conflicts with declared policy: " + root.id());
        });
        return new RepresentationBundle(input.analysis(), input.repositorySnapshots(), input.buildUnits(),
                input.sourceRoots(), decisions, input.sourceFiles(), input.entities(), input.javaTypes(),
                input.executables(), input.fields(), input.annotationFacts(), input.lexicalFacts(),
                input.commentFacts(), input.invocationSites(), input.relations(), input.diagnostics(),
                input.coverage(), input.extensions());
    }
}
