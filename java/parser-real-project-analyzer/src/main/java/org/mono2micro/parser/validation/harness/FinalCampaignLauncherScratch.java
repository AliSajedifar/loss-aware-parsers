package org.mono2micro.parser.validation.harness;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import org.mono2micro.parser.contract.Hashing;

/** Operational child-process evidence kept outside the scientific staging directory. */
final class FinalCampaignLauncherScratch {
    private static final String ROOT_NAME = ".launcher-scratch";
    private static final String EVIDENCE_VERSION =
            "final-java-launcher-operational-evidence-v1";

    private FinalCampaignLauncherScratch() { }

    static Session create(Path scientificStaging, String executionId) throws IOException {
        Path staging = scientificStaging.toAbsolutePath().normalize();
        BasicFileAttributes stagingAttributes = Files.readAttributes(staging,
                BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!stagingAttributes.isDirectory() || stagingAttributes.isSymbolicLink()
                || stagingAttributes.isOther() || Files.isSymbolicLink(staging)) {
            throw invalid("Scientific staging root is absent or linked: " + staging);
        }
        if (executionId == null || !executionId.startsWith("execution:")) {
            throw invalid("Launcher scratch requires an exact execution id");
        }
        Path parent = staging.getParent();
        if (parent == null) throw invalid("Scientific staging parent is absent");
        // Prefer the nearest campaign lifecycle cache. Deep subject/revision output paths can
        // exceed the legacy Windows working-directory limit once a scratch child is appended.
        // Execution IDs are globally unique within the campaign, so their digest safely scopes
        // this shorter operational root without weakening create-once custody.
        Path launcherRoot = lifecycleRoot(parent).resolve(ROOT_NAME);
        createDirectoryIfAbsent(launcherRoot);
        requireUnlinkedDirectory(launcherRoot, "launcher scratch root");

        String identity = Hashing.sha256Hex(executionId).substring(0, 24);
        Path executionRoot = launcherRoot.resolve("execution-" + identity);
        Files.createDirectory(executionRoot);
        requireUnlinkedDirectory(executionRoot, "execution launcher scratch");
        return new Session(staging, executionRoot, executionRoot.resolve("stdout.log"),
                executionRoot.resolve("stderr.log"));
    }

    private static Path lifecycleRoot(Path startingAt) {
        for (Path candidate = startingAt; candidate != null; candidate = candidate.getParent()) {
            Path name = candidate.getFileName();
            if (name != null && name.toString().equals(".pilot-cache")) return candidate;
            // A linked worktree may itself live below another checkout's .pilot-cache. Never let
            // its operational evidence escape the current repository boundary.
            if (Files.exists(candidate.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) break;
        }
        return startingAt;
    }

    private static void createDirectoryIfAbsent(Path directory) throws IOException {
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
        try {
            Files.createDirectory(directory);
        } catch (FileAlreadyExistsException concurrentCreation) {
            // A different serial execution can create the shared sibling root first.
        }
    }

    private static void requireUnlinkedDirectory(Path directory, String label) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(directory,
                BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory() || attributes.isSymbolicLink() || attributes.isOther()
                || Files.isSymbolicLink(directory)) {
            throw invalid(label + " is absent or linked: " + directory);
        }
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    record Session(Path scientificStaging, Path root, Path stdout, Path stderr) {
        Session {
            scientificStaging = scientificStaging.toAbsolutePath().normalize();
            root = root.toAbsolutePath().normalize();
            stdout = stdout.toAbsolutePath().normalize();
            stderr = stderr.toAbsolutePath().normalize();
        }

        void recordSealedLaunch(SealedRuntimeClasspathLauncher.LaunchResult launch)
                throws IOException {
            if (!stdout.equals(launch.stdout()) || !stderr.equals(launch.stderr())) {
                throw invalid("Sealed launch streams differ from launcher scratch");
            }
            Path argumentFile = launch.argumentFile();
            String argumentPath = "NOT_USED";
            String argumentSha256 = "NOT_USED";
            String launchMode = "SEALED_DIRECT";
            if (argumentFile != null) {
                Path normalized = argumentFile.toAbsolutePath().normalize();
                if (!normalized.startsWith(root) || !Files.isRegularFile(normalized,
                        LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(normalized)) {
                    throw invalid("Sealed argument file is outside launcher scratch");
                }
                if (!Hashing.sha256HexOfFile(normalized).equals(launch.argumentFileSha256())) {
                    throw invalid("Sealed argument-file hash differs");
                }
                argumentPath = normalized.toString();
                argumentSha256 = launch.argumentFileSha256();
                launchMode = "SEALED_ARGUMENT_FILE";
            }
            writeEvidence(launchMode, launch.processId(), argumentPath, argumentSha256,
                    launch.stdoutSha256(), launch.stderrSha256());
        }

        void recordDirectLaunch(long processId) throws IOException {
            writeEvidence("DIRECT_CLASSPATH", processId, "NOT_USED", "NOT_USED",
                    Hashing.sha256HexOfFile(stdout), Hashing.sha256HexOfFile(stderr));
        }

        void copyWorkerStreamsIntoScientificStaging() throws IOException {
            copyStream(stdout, scientificStaging.resolve("stdout.log"));
            copyStream(stderr, scientificStaging.resolve("stderr.log"));
        }

        private void writeEvidence(String launchMode, long processId, String argumentPath,
                                   String argumentSha256, String stdoutSha256,
                                   String stderrSha256) throws IOException {
            if (processId <= 0L) throw invalid("Launcher process id is invalid");
            String rows = "evidence_version\t" + EVIDENCE_VERSION + "\n"
                    + "launch_mode\t" + launchMode + "\n"
                    + "process_id\t" + processId + "\n"
                    + "argument_file_path\t" + argumentPath + "\n"
                    + "argument_file_sha256\t" + argumentSha256 + "\n"
                    + "stdout_sha256\t" + stdoutSha256 + "\n"
                    + "stderr_sha256\t" + stderrSha256 + "\n";
            Files.writeString(root.resolve("launcher-evidence.tsv"), rows,
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
        }

        private static void copyStream(Path source, Path target) throws IOException {
            if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(source)) {
                throw invalid("Launcher stream evidence is absent or linked: " + source);
            }
            Files.copy(source, target);
        }
    }
}
