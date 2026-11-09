package org.mono2micro.parser.intake;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MavenEffectiveModelLanguageLevelTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void readsCompilerPluginSourceConfiguration() throws Exception {
        var model = read("""
                <build><plugins><plugin>
                  <artifactId>maven-compiler-plugin</artifactId>
                  <configuration><source>1.8</source><target>1.8</target></configuration>
                </plugin></plugins></build>
                """);

        assertThat(model.languageLevel()).isEqualTo(8);
    }

    @Test
    void prefersCompilerPluginReleaseToSourceAndTarget() throws Exception {
        var model = read("""
                <build><plugins><plugin>
                  <groupId>org.apache.maven.plugins</groupId>
                  <artifactId>maven-compiler-plugin</artifactId>
                  <configuration><release>17</release><source>11</source><target>11</target></configuration>
                </plugin></plugins></build>
                """);

        assertThat(model.languageLevel()).isEqualTo(17);
    }

    @Test
    void readsExecutionLevelCompilerConfiguration() throws Exception {
        var model = read("""
                <build><plugins><plugin>
                  <artifactId>maven-compiler-plugin</artifactId>
                  <executions><execution><configuration><source>21</source></configuration></execution></executions>
                </plugin></plugins></build>
                """);

        assertThat(model.languageLevel()).isEqualTo(21);
    }

    @Test
    void preservesExistingPropertyPrecedence() throws Exception {
        var model = read("""
                <properties><maven.compiler.source>15</maven.compiler.source></properties>
                <build><plugins><plugin>
                  <artifactId>maven-compiler-plugin</artifactId>
                  <configuration><release>8</release></configuration>
                </plugin></plugins></build>
                """);

        assertThat(model.languageLevel()).isEqualTo(15);
    }

    private MavenProjectIntake.EffectiveModel read(String content) throws Exception {
        Path effectivePom = temporaryDirectory.resolve("effective-pom.xml");
        Files.writeString(effectivePom, """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>sample</artifactId>
                  <version>1.0.0</version>
                """ + content + "</project>\n");
        return new MavenProjectIntake().effectiveModel(effectivePom);
    }
}
