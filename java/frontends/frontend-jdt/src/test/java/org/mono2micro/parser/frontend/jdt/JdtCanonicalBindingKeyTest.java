package org.mono2micro.parser.frontend.jdt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * Known-answer control for the canonical Eclipse JDT binding-key form. Every observed pair below
 * was captured from real JDT bindings: the left column is what a declaring compilation unit
 * presents, the right column is what a cross-unit use site presents for the same declaration.
 */
class JdtCanonicalBindingKeyTest {
    private static final String CU_PATH =
            "C:\\Users\\Ali\\AppData\\Local\\Temp\\ctor-diag-2695469878728741102\\p\\Primary";

    @Test void aDeclaringUnitKeyIsAlreadyCanonical() {
        assertThat(JdtResolutionMapper.canonicalBindingKey("Lp/Primary;.()V"))
                .isEqualTo("Lp/Primary;.()V");
        assertThat(JdtResolutionMapper.canonicalBindingKey("Lp/Primary$Nested;.()V"))
                .isEqualTo("Lp/Primary$Nested;.()V");
        assertThat(JdtResolutionMapper.canonicalBindingKey("Lp/Primary~Data;.value()Ljava/lang/String;"))
                .isEqualTo("Lp/Primary~Data;.value()Ljava/lang/String;");
    }

    @Test void aCrossUnitSecondaryTypeKeyLosesOnlyItsOperationalPath() {
        assertThat(JdtResolutionMapper.canonicalBindingKey("Lp/" + CU_PATH + "~Data;"))
                .isEqualTo("Lp/Primary~Data;");
        assertThat(JdtResolutionMapper.canonicalBindingKey(
                "Lp/" + CU_PATH + "~Data;.(Ljava/lang/String;)V"))
                .isEqualTo("Lp/Primary~Data;.(Ljava/lang/String;)V");
        assertThat(JdtResolutionMapper.canonicalBindingKey("Lp/" + CU_PATH + "~Secondary;.()V"))
                .isEqualTo("Lp/Primary~Secondary;.()V");
        assertThat(JdtResolutionMapper.canonicalBindingKey("Lp/" + CU_PATH + "~Choice;.values()[Lp/Choice;"))
                .isEqualTo("Lp/Primary~Choice;.values()[Lp/Choice;");
    }

    @Test void aCrossUnitPrimaryTypeKeyAlsoLosesItsRedundantCompilationUnitQualifier() {
        assertThat(JdtResolutionMapper.canonicalBindingKey("Lp/" + CU_PATH + "~Primary;.()V"))
                .isEqualTo("Lp/Primary;.()V");
        assertThat(JdtResolutionMapper.canonicalBindingKey("Lp/" + CU_PATH + "~Primary;.(I)V"))
                .isEqualTo("Lp/Primary;.(I)V");
        assertThat(JdtResolutionMapper.canonicalBindingKey("Lp/" + CU_PATH + "~Primary$Nested;.()V"))
                .isEqualTo("Lp/Primary$Nested;.()V");
        assertThat(JdtResolutionMapper.canonicalBindingKey("Lp/" + CU_PATH + "~Primary$Inner;.(Lp/Primary;)V"))
                .isEqualTo("Lp/Primary$Inner;.(Lp/Primary;)V");
        assertThat(JdtResolutionMapper.canonicalBindingKey("Lp/" + CU_PATH + "~Primary<TT;>;"))
                .isEqualTo("Lp/Primary<TT;>;");
        assertThat(JdtResolutionMapper.canonicalBindingKey("Lp/" + CU_PATH + "~Primary<TT;>.Inner;"))
                .isEqualTo("Lp/Primary<TT;>.Inner;");
        assertThat(JdtResolutionMapper.canonicalBindingKey(
                "Lp/" + CU_PATH + "~Primary;.hit()Ljava/lang/String;"))
                .isEqualTo("Lp/Primary;.hit()Ljava/lang/String;");
    }

    @Test void theCanonicalFormIsIdempotentAndDefaultPackageSafe() {
        String canonical = JdtResolutionMapper.canonicalBindingKey("Lp/" + CU_PATH + "~Data;.value()V");
        assertThat(JdtResolutionMapper.canonicalBindingKey(canonical)).isEqualTo(canonical);
        assertThat(JdtResolutionMapper.canonicalBindingKey("L" + CU_PATH + "~Data;"))
                .isEqualTo("LPrimary~Data;");
        assertThat(JdtResolutionMapper.canonicalBindingKey("L" + CU_PATH + "~Primary;"))
                .isEqualTo("LPrimary;");
    }

    @Test void anOperationalPathThatSurvivesRewritingFailsClosed() {
        assertThatThrownBy(() -> JdtResolutionMapper.canonicalBindingKey("Lp/C:/build/p/Primary~Data;"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("operational path");
    }

    @Test void distinctDeclarationsNeverCollapseOntoOneCanonicalKey() {
        assertThat(JdtResolutionMapper.canonicalBindingKey("Lp/" + CU_PATH + "~Data;"))
                .isNotEqualTo(JdtResolutionMapper.canonicalBindingKey("Lp/" + CU_PATH + "~Secondary;"));
        assertThat(JdtResolutionMapper.canonicalBindingKey("Lp/" + CU_PATH + "~Primary;.()V"))
                .isNotEqualTo(JdtResolutionMapper.canonicalBindingKey("Lp/" + CU_PATH + "~Primary;.(I)V"));
        assertThat(JdtResolutionMapper.canonicalBindingKey("Lalpha/Pair~Pair;.()V"))
                .isNotEqualTo(JdtResolutionMapper.canonicalBindingKey("Lbeta/Pair~Pair;.()V"));
    }
}
