package org.mono2micro.parser.scope;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.contract.M2mCanonical;

public record ScopeManifest(String version, List<ScopeRule> rules, String checksum) {
    public ScopeManifest(String version, List<ScopeRule> rules) {
        this(version, sorted(rules), calculate(version, sorted(rules)));
    }

    public ScopeManifest {
        if (version == null || version.isBlank()) throw new IllegalArgumentException("version is required");
        rules = sorted(rules);
        String expected = calculate(version, rules);
        if (!expected.equals(checksum)) throw new IllegalArgumentException("Scope manifest checksum mismatch");
    }

    private static List<ScopeRule> sorted(List<ScopeRule> rules) {
        Objects.requireNonNull(rules, "rules");
        return rules.stream().sorted(Comparator.comparingInt((ScopeRule r) -> r.pathPrefix().length()).reversed()
                .thenComparing(ScopeRule::pathPrefix)).toList();
    }

    private static String calculate(String version, List<ScopeRule> rules) {
        Comparator<ScopeRule> tupleOrder = Comparator
                .comparing(ScopeRule::pathPrefix, M2mCanonical.utf8Order())
                .thenComparing(rule -> rule.inclusion().name(), M2mCanonical.utf8Order())
                .thenComparing(rule -> rule.role().name(), M2mCanonical.utf8Order())
                .thenComparing(ScopeRule::reason, M2mCanonical.utf8Order());
        List<String> canonicalRules = rules.stream().sorted(tupleOrder).map(r -> String.join("|",
                        M2mCanonical.segment("path", r.pathPrefix()),
                        M2mCanonical.segment("inclusion", r.inclusion().name()),
                        M2mCanonical.segment("role", r.role().name()),
                        M2mCanonical.segment("reason", r.reason()))).toList();
        String body = M2mCanonical.segment("version", version) + '|'
                + M2mCanonical.list(canonicalRules);
        return M2mCanonical.hash("m2m-scope-manifest-v1", body);
    }
}
