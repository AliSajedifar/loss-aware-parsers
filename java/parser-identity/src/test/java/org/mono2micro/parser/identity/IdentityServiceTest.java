package org.mono2micro.parser.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class IdentityServiceTest {
    @Test
    void semanticKeyEncodingIsIndependentOfMapIterationOrder() {
        SemanticKey first = SemanticKey.of(IdentityKind.TYPE, Map.of("file", "f", "name", "A"));
        SemanticKey second = SemanticKey.of(IdentityKind.TYPE, Map.of("name", "A", "file", "f"));
        IdentityService service = new IdentityService();

        assertThat(first.canonicalString()).isEqualTo(second.canonicalString());
        assertThat(service.idFor(first)).isEqualTo(service.idFor(second));
    }

    @Test
    void resolvedSemanticNameCannotAffectDeclarationIdentity() {
        SemanticKey full = IdentityKeyBuilders.executable("owner", "m", List.of("List<Bar>"), 0, false);
        SemanticKey degraded = IdentityKeyBuilders.executable("owner", "m", List.of(" List < Bar > "), 0, false);
        assertThat(new IdentityService().idFor(full)).isEqualTo(new IdentityService().idFor(degraded));
    }

    @Test
    void equalKeyWithConflictingFactIsFatal() {
        IdentityService service = new IdentityService();
        SemanticKey key = SemanticKey.of(IdentityKind.FIELD, Map.of("owner", "o", "name", "x"));
        service.register(key, "fact-a");
        assertThatThrownBy(() -> service.register(key, "fact-b"))
                .isInstanceOf(IdentityConflictException.class)
                .hasMessageContaining("ID_DUPLICATE_CONFLICT");
    }

    @Test
    void pathNormalizationRejectsParentTraversal() {
        assertThatThrownBy(() -> IdentityKeyBuilders.normalizePath("src/../other"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
