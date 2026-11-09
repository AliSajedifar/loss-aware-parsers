package org.mono2micro.parser.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class MavenDependencyListParserTest {
    @Test void dependencyFreeMetadataAllowsEmptyClasspath() {
        assertThat(MavenProjectIntake.parseClasspath("", false)).isEmpty();
        assertThat(MavenProjectIntake.parseClasspath("\r\n  \r\n", false)).isEmpty();
    }

    @Test void declaredDependenciesCannotUseEmptyClasspath() {
        assertThatThrownBy(() -> MavenProjectIntake.parseClasspath("", true))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("declared compile dependencies");
    }

    @Test void nonemptyClasspathStillRequiresRealArtifacts(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) {
        assertThatThrownBy(() -> MavenProjectIntake.parseClasspath(root.resolve("missing.jar").toString(), true))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("artifact missing");
    }

    @Test
    void parsesNormalDependencyLine() {
        var entry = parse("com.example:alpha:jar:1.2.3:compile:/repo/com/example/alpha/1.2.3/alpha-1.2.3.jar");

        assertThat(entry.coordinate()).isEqualTo("com.example:alpha:jar:1.2.3");
        assertThat(entry.scope()).isEqualTo("compile");
        assertThat(entry.artifactPath()).isEqualTo("/repo/com/example/alpha/1.2.3/alpha-1.2.3.jar");
    }

    @Test
    void parsesOptionalDependencyLine() {
        var entry = parse("com.example:alpha:jar:1.2.3:compile:/repo/alpha-1.2.3.jar (optional)");

        assertThat(entry.artifactPath()).isEqualTo("/repo/alpha-1.2.3.jar");
    }

    @Test
    void parsesOptionalDependencyWithModuleSuffix() {
        var entry = parse("org.projectlombok:lombok:jar:1.18.20:compile:/repo/lombok-1.18.20.jar "
                + "(optional) -- module lombok");

        assertThat(entry.coordinate()).isEqualTo("org.projectlombok:lombok:jar:1.18.20");
        assertThat(entry.scope()).isEqualTo("compile");
        assertThat(entry.artifactPath()).isEqualTo("/repo/lombok-1.18.20.jar");
    }

    @Test
    void toleratesMultipleSpacesInFieldsAndAnnotations() {
        var entry = parse("  com.example : alpha : jar : 1.2.3 : runtime : /repo/alpha.jar   "
                + "( optional )    --    module    com.example.alpha   ");

        assertThat(entry.coordinate()).isEqualTo("com.example:alpha:jar:1.2.3");
        assertThat(entry.scope()).isEqualTo("runtime");
        assertThat(entry.artifactPath()).isEqualTo("/repo/alpha.jar");
    }

    @Test
    void parsesWindowsPathWithoutTreatingDriveColonAsCoordinateSyntax() {
        var entry = parse("com.example:alpha:jar:1.2.3:compile:C:\\m2\\com\\example\\alpha\\1.2.3\\alpha-1.2.3.jar");

        assertThat(entry.artifactPath()).isEqualTo("C:\\m2\\com\\example\\alpha\\1.2.3\\alpha-1.2.3.jar");
    }

    @Test
    void parsesLinuxPathContainingAColon() {
        var entry = parse("com.example:alpha:jar:tests:1.2.3:test:/var/cache/m2:sealed/alpha-1.2.3-tests.jar");

        assertThat(entry.coordinate()).isEqualTo("com.example:alpha:jar:tests:1.2.3");
        assertThat(entry.scope()).isEqualTo("test");
        assertThat(entry.artifactPath()).isEqualTo("/var/cache/m2:sealed/alpha-1.2.3-tests.jar");
    }

    @Test
    void rejectsMissingCoordinateComponent() {
        assertThatThrownBy(() -> parse(":alpha:jar:1.2.3:compile:/repo/alpha.jar"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missing coordinate component");
    }

    @Test
    void rejectsMalformedDependencyLine() {
        assertThatThrownBy(() -> parse("com.example:alpha:jar:1.2.3:compile:not-an-absolute-path"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no absolute artifact path");
    }

    @Test
    void preservesAnnotationWordsWhenTheyAreValidPathText() {
        var entry = parse("com.example:alpha:jar:1.2.3:compile:"
                + "/repo/cache (optional)/-- module-cache/alpha-1.2.3.jar");

        assertThat(entry.artifactPath())
                .isEqualTo("/repo/cache (optional)/-- module-cache/alpha-1.2.3.jar");
    }

    private MavenProjectIntake.DependencyListEntry parse(String line) {
        return MavenProjectIntake.parseDependencyListLine(line);
    }
}
