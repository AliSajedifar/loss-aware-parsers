package org.mono2micro.parser.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class IntakeIsolationTest {
    @Test
    void productionClasspathContainsNoFixtureHarnessOrOracleResources() {
        assertThatThrownBy(() -> Class.forName("org.mono2micro.parser.validation.harness.SyntheticFixtureLoader"))
                .isInstanceOf(ClassNotFoundException.class);
        assertThat(RealProjectIntake.class.getResource("/baselines/B01/oracle.json")).isNull();
        assertThat(RealProjectIntake.class.getResource("/oracle.json")).isNull();
    }

    @Test
    void intakeBytecodeDoesNotLinkSyntheticOrOraclePackages() throws Exception {
        for (Class<?> type : new Class<?>[] { RealProjectIntake.class, MavenProjectIntake.class,
                GitRepositoryInspector.class, SourceInventoryBuilder.class }) {
            String resource = "/" + type.getName().replace('.', '/') + ".class";
            byte[] bytes;
            try (var input = type.getResourceAsStream(resource)) {
                bytes = input.readAllBytes();
            }
            String constants = new String(bytes, StandardCharsets.ISO_8859_1).toLowerCase();
            assertThat(constants).doesNotContain("validation/harness", "frontend/fixture", "oracle");
        }
    }
}
