package org.mono2micro.parser.contract;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

public final class RequirementCatalog {
    public static final Set<RequirementId> BASELINE_P0 = ids(
            "JPR-SCOPE-001", "JPR-SCOPE-002",
            "JPR-BUILD-001", "JPR-BUILD-002", "JPR-BUILD-003",
            "JPR-ENT-001", "JPR-ENT-002", "JPR-ID-001", "JPR-LEX-001",
            "JPR-REL-001", "JPR-REL-002", "JPR-REL-003",
            "JPR-RES-001", "JPR-RES-002", "JPR-DIAG-001", "JPR-COV-001",
            "JPR-REP-001", "JPR-REP-002", "JPR-REP-003", "JPR-DET-001",
            "JPR-ADAPT-001", "JPR-VAL-001");

    public static final Set<RequirementId> P1 = ids(
            "JPR-ENT-003", "JPR-LEX-002", "JPR-REL-004", "JPR-ANN-001",
            "JPR-GEN-001", "JPR-CONF-001");

    public static final Set<RequirementId> PROFILE_OR_DEFERRED = ids(
            "JPR-LEX-003", "JPR-EXT-001", "JPR-EXT-002", "JPR-EXT-003",
            "JPR-ADV-001", "JPR-ADV-002");

    public static final Set<RequirementId> ALL;

    static {
        TreeSet<RequirementId> all = new TreeSet<>();
        all.addAll(BASELINE_P0);
        all.addAll(P1);
        all.addAll(PROFILE_OR_DEFERRED);
        if (all.size() != 34) {
            throw new IllegalStateException("Requirement catalog must contain exactly 34 JPR IDs");
        }
        ALL = Set.copyOf(all);
    }

    private RequirementCatalog() {}

    private static Set<RequirementId> ids(String... values) {
        TreeSet<RequirementId> result = new TreeSet<>();
        List.of(values).stream().map(RequirementId::of).forEach(result::add);
        return Set.copyOf(result);
    }
}

