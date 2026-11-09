package org.mono2micro.parser.intake;

import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;

public final class IntakeArtifactWriter {
    private final ObjectMapper json = new ObjectMapper()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .enable(SerializationFeature.INDENT_OUTPUT);

    public void write(Path output, RepositoryIntakeRequest request, RealProjectIntake.IntakeExecution execution)
            throws IOException {
        if (Files.exists(output)) throw new IllegalArgumentException("Intake output already exists: " + output);
        Files.createDirectories(output);
        RealProjectIntakeResult result = execution.result();
        writeJson(output.resolve("subject-content-manifest.json"), result.repositorySnapshot());
        writeJson(output.resolve("source-inventory.json"), result.sourceInventory());
        writeJson(output.resolve("java-path-scope-ledger.json"), result.javaPathScopeLedger());
        writeBytes(output.resolve("effective-pom.xml"), execution.mavenEvidence().effectivePom());
        writeBytes(output.resolve("dependency-tree.txt"), execution.mavenEvidence().dependencyTree());
        writeJson(output.resolve("compile-classpath.json"), result.mavenProject());
        writeJson(output.resolve("project-model.json"), result.projectModel());
        writeBytes(output.resolve("active-profiles.txt"), execution.mavenEvidence().activeProfiles());
        writeBytes(output.resolve("effective-settings.xml"), execution.mavenEvidence().effectiveSettings());
        Map<String, Object> environment = new LinkedHashMap<>();
        environment.put("checkout_root", request.repositoryPath().toString());
        environment.put("filesystem_encoding", request.environment().filesystemEncoding());
        environment.put("isolated_maven_repository", request.environment().isolatedMavenRepository().toString());
        environment.put("isolated_maven_user_home", request.environment().isolatedMavenUserHome().toString());
        environment.put("java_home", request.environment().javaHome().toString());
        environment.put("locale", request.environment().locale());
        environment.put("maven_offline", request.environment().offline());
        environment.put("operating_system", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        environment.put("architecture", System.getProperty("os.arch"));
        environment.put("timezone", request.environment().timezone());
        environment.put("timeout_millis", request.environment().timeoutMillis());
        writeJson(output.resolve("environment.json"), environment);
    }

    private void writeJson(Path path, Object value) throws IOException {
        byte[] bytes = json.writeValueAsBytes(value);
        byte[] newline = "\n".getBytes(StandardCharsets.UTF_8);
        byte[] terminated = java.util.Arrays.copyOf(bytes, bytes.length + newline.length);
        System.arraycopy(newline, 0, terminated, bytes.length, newline.length);
        writeBytes(path, terminated);
    }

    private void writeBytes(Path path, byte[] bytes) throws IOException {
        Files.write(path, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }
}
