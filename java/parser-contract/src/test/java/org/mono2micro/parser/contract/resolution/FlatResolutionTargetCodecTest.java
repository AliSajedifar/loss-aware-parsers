package org.mono2micro.parser.contract.resolution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class FlatResolutionTargetCodecTest {
    private static final String EXTERNAL_ID = "external:" + "1".repeat(64);
    private static final String EXCLUDED_ID = "type:" + "2".repeat(64);
    private static final String ROOT_ID = "root:" + "3".repeat(64);
    private static final String ORIGIN = "maven:sample:library:1@sha256:" + "4".repeat(64);

    @Test void externalTargetRoundTripsWithAttributedOrigin() {
        var reference = new SymbolReference.External(
                EXTERNAL_ID, "sample.Library.call(java.lang.String)", ORIGIN);

        String encoded = FlatResolutionTargetCodec.encodeExternal(reference);

        assertThat(FlatResolutionTargetCodec.decodeExternal(encoded)).hasValueSatisfying(value -> {
            assertThat(value.externalId()).isEqualTo(EXTERNAL_ID);
            assertThat(value.descriptor()).isEqualTo("sample.Library.call(java.lang.String)");
            assertThat(value.origin()).isEqualTo(ORIGIN);
        });
    }

    @Test void projectExcludedTargetRoundTripsWithScopeRootEvidence() {
        var reference = new SymbolReference.ProjectExcluded(
                EXCLUDED_ID, ROOT_ID, "excluded.api.Target");

        String encoded = FlatResolutionTargetCodec.encodeProjectExcluded(reference);

        assertThat(FlatResolutionTargetCodec.decodeProjectExcluded(encoded))
                .hasValueSatisfying(value -> {
                    assertThat(value.stableId()).isEqualTo(EXCLUDED_ID);
                    assertThat(value.descriptor()).isEqualTo("excluded.api.Target");
                    assertThat(value.scopeRootId()).isEqualTo(ROOT_ID);
                });
    }

    @Test void legacyBareProjectExcludedIdentityIsExplicitlyUncertifiable() {
        assertThat(FlatResolutionTargetCodec.decodeProjectExcluded(EXCLUDED_ID)).isEmpty();
    }

    @Test void malformedOrUnattributedTargetsCannotBePublishedByTheCodec() {
        assertThat(FlatResolutionTargetCodec.decodeProjectExcluded(
                EXCLUDED_ID + "|excluded.api.Target|scope_root=root:missing")).isEmpty();
        assertThat(FlatResolutionTargetCodec.decodeExternal(
                EXTERNAL_ID + "||origin=" + ORIGIN)).isEmpty();
        assertThat(FlatResolutionTargetCodec.decodeExternal(
                EXTERNAL_ID + "|sample|origin=forged|origin=" + ORIGIN)).isEmpty();
        assertThat(FlatResolutionTargetCodec.decodeExternal(
                EXTERNAL_ID + "|sample.Library|origin=classpath")).isEmpty();
        assertThat(FlatResolutionTargetCodec.decodeExternal(
                EXTERNAL_ID + "|sample\rLibrary|origin=" + ORIGIN)).isEmpty();
        assertThat(FlatResolutionTargetCodec.decodeProjectExcluded(
                EXCLUDED_ID + "|sample|scope_root=forged|scope_root=" + ROOT_ID)).isEmpty();
        assertThat(FlatResolutionTargetCodec.decodeExternal(
                EXTERNAL_ID + "|sample|scope_root=forged|origin=" + ORIGIN)).isEmpty();
        assertThat(FlatResolutionTargetCodec.decodeProjectExcluded(
                EXCLUDED_ID + "|sample|origin=forged|scope_root=" + ROOT_ID)).isEmpty();
        assertThat(FlatResolutionTargetCodec.decodeProjectExcluded(
                EXCLUDED_ID + "|sample\nTarget|scope_root=" + ROOT_ID)).isEmpty();
        assertThatThrownBy(() -> FlatResolutionTargetCodec.encodeExternal(
                new SymbolReference.External(EXTERNAL_ID, "sample.Library", "classpath")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Attributed external origin");
        assertThatThrownBy(() -> FlatResolutionTargetCodec.encodeExternal(
                new SymbolReference.External(EXTERNAL_ID,
                        "sample|origin=forged", ORIGIN)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unambiguous");
        assertThatThrownBy(() -> FlatResolutionTargetCodec.encodeExternal(
                new SymbolReference.External(EXTERNAL_ID, "sample.Library",
                        "maven:sample|origin=forged@sha256:" + "5".repeat(64))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unambiguous");
        assertThatThrownBy(() -> FlatResolutionTargetCodec.encodeProjectExcluded(
                new SymbolReference.ProjectExcluded(EXCLUDED_ID, ROOT_ID,
                        "sample|scope_root=forged")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unambiguous");
        assertThatThrownBy(() -> FlatResolutionTargetCodec.encodeExternal(
                new SymbolReference.External(EXTERNAL_ID,
                        "sample|scope_root=forged", ORIGIN)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unambiguous");
        assertThatThrownBy(() -> FlatResolutionTargetCodec.encodeProjectExcluded(
                new SymbolReference.ProjectExcluded(EXCLUDED_ID, ROOT_ID,
                        "sample|origin=forged")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unambiguous");
    }
}
