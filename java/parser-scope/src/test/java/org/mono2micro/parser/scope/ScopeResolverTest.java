package org.mono2micro.parser.scope;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScopeResolverTest {
    @Test void longestExplicitRuleWinsAndUnknownPathsRemainUnresolved() {
        var manifest = new ScopeManifest("1.0", List.of(
                new ScopeRule("src", ScopeInclusion.INCLUDED, SourceRole.PRODUCTION, "source"),
                new ScopeRule("src/test", ScopeInclusion.EXCLUDED, SourceRole.TEST, "tests-disabled")));
        var resolver = new ScopeResolver();
        assertThat(resolver.resolve("src/test/A.java", manifest, SourceOrigin.DISCOVERED).inclusion())
                .isEqualTo(ScopeInclusion.EXCLUDED);
        assertThat(resolver.resolve("misc/A.java", manifest, SourceOrigin.DISCOVERED).inclusion())
                .isEqualTo(ScopeInclusion.UNRESOLVED);
    }

    @Test void multiRootHashUsesNormativeTupleOrderIndependentOfInsertionOrder() {
        var first = new ScopeRule("aa", ScopeInclusion.INCLUDED, SourceRole.PRODUCTION, "first");
        var second = new ScopeRule("b", ScopeInclusion.INCLUDED, SourceRole.PRODUCTION, "second");

        var forward = new ScopeManifest("1.0", List.of(first, second));
        var reverse = new ScopeManifest("1.0", List.of(second, first));

        assertThat(reverse.checksum()).isEqualTo(forward.checksum());
        assertThat(forward.checksum())
                .isEqualTo("1560e6f4824cbbe25525516f49710607c5335b4774190c62ceb4cb508f7922a2");
    }
}
