package org.mono2micro.parser.validation.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension;
import org.mono2micro.parser.representation.RepresentationBundle;
import org.mono2micro.parser.validation.SemanticInvariantValidator;

class JavaStaticSemanticsProfileIntegrationTest {
    private static final Path B03 = Path.of("..", "fixtures", "B03-calls-entities-identity")
            .toAbsolutePath().normalize();

    @Test void profileCannotPublishAnEmptyProjectionWhenFrontendEvidenceIsUnavailable() throws Exception {
        LoadedFixtureTopology baseline = new SyntheticFixtureLoader().loadTopology(B03, "degraded");
        ObjectNode profileVariant = baseline.variant().deepCopy();
        profileVariant.putArray("active_profiles").add(JavaStaticSemanticsExtension.PROFILE_ID);
        var profiled = new LoadedFixtureTopology(baseline.fixtureRoot(), baseline.fixtureId(),
                baseline.fixtureStatus(), baseline.manifest(), baseline.variantId(), profileVariant,
                baseline.buildUnits(), baseline.oracleSnapshot());

        assertThatThrownBy(() -> new SyntheticFixtureExecutor().executeTopology(profiled))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Base Java type must have exactly one TYPE_DETAIL")
                .hasMessageContaining("Every parsed Java source requires one annotation-occurrence extension")
                .hasMessageContaining("Java invocation detail/site projection is not one-to-one");

        RepresentationBundle unprofiled = new SyntheticFixtureExecutor().executeTopology(baseline).bundle();
        assertThat(unprofiled.analysis().activeProfiles()).isEmpty();
        assertThat(unprofiled.extensions()).isEmpty();
        assertThat(new SemanticInvariantValidator().validate(unprofiled).errors()).isEmpty();
        baseline.oracleSnapshot().assertUnchanged();
    }
}
