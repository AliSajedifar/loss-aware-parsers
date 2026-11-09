package org.mono2micro.parser.contract;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class RequirementCatalogTest {
    @Test
    void containsTheAuthoritativeThirtyFourRequirements() {
        assertThat(RequirementCatalog.ALL).hasSize(34);
        assertThat(RequirementCatalog.BASELINE_P0).contains(RequirementId.of("JPR-ID-001"));
        assertThat(RequirementCatalog.PROFILE_OR_DEFERRED).contains(RequirementId.of("JPR-ADV-002"));
    }
}

