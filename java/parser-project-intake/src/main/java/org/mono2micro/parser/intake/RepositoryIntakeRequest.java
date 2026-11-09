package org.mono2micro.parser.intake;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** Candidate-neutral authority needed to acquire one real repository build unit. */
public record RepositoryIntakeRequest(
        Path repositoryPath,
        String repositoryKey,
        String expectedCommit,
        String buildDescriptor,
        SourceScope sourceScope,
        IntakeEnvironmentControls environment) {

    public RepositoryIntakeRequest {
        if (repositoryPath == null) throw new IllegalArgumentException("repositoryPath is required");
        repositoryPath = repositoryPath.toAbsolutePath().normalize();
        if (!Files.isDirectory(repositoryPath))
            throw new IllegalArgumentException("repositoryPath is not a directory: " + repositoryPath);
        repositoryKey = IntakeText.requireText(repositoryKey, "repositoryKey");
        expectedCommit = IntakeText.requireText(expectedCommit, "expectedCommit").toLowerCase(java.util.Locale.ROOT);
        if (!expectedCommit.matches("[0-9a-f]{40}"))
            throw new IllegalArgumentException("expectedCommit must be a full lowercase Git commit");
        buildDescriptor = IntakePaths.requireRelative(buildDescriptor, "buildDescriptor");
        Objects.requireNonNull(sourceScope, "sourceScope");
        Objects.requireNonNull(environment, "environment");
    }
}
