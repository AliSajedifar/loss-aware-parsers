package org.mono2micro.parser.intake;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityService;

final class GitRepositoryInspector {
    private final ControlledProcessRunner processes = new ControlledProcessRunner();

    RepositorySnapshotManifest inspect(Path repository, String repositoryKey, String expectedCommit,
                                       Duration timeout) throws IOException {
        String commit = gitText(repository, timeout, "rev-parse", "HEAD^{commit}");
        if (!commit.equals(expectedCommit))
            throw new IllegalArgumentException("Repository HEAD does not match expected commit: " + commit);
        String tree = gitText(repository, timeout, "rev-parse", "HEAD^{tree}");
        ControlledProcessResult status = git(repository, timeout, "status", "--porcelain=v1", "-z",
                "--untracked-files=all");
        requireSuccess(status, "git status");
        boolean clean = status.standardOutput().length == 0;
        if (!clean) throw new IllegalArgumentException("Repository worktree is not clean");

        ControlledProcessResult submodules = git(repository, timeout, "submodule", "status", "--recursive");
        requireSuccess(submodules, "git submodule status");
        String submoduleHash = Hashing.sha256Hex(normalizeLines(submodules.standardOutput()));

        ControlledProcessResult tracked = git(repository, timeout, "ls-files", "--stage", "-z");
        requireSuccess(tracked, "git ls-files");
        List<RepositoryContentEntry> entries = parseEntries(repository, tracked.standardOutput());
        String manifestHash = RepositorySnapshotManifest.calculateContentHash(entries);
        String key = IdentityKeyBuilders.snapshot(repositoryKey, commit, submoduleHash, manifestHash)
                .canonicalString();
        String snapshotId = new IdentityService().register(
                IdentityKeyBuilders.snapshot(repositoryKey, commit, submoduleHash, manifestHash), key).value();
        return new RepositorySnapshotManifest(snapshotId, repositoryKey, commit, tree, submoduleHash,
                manifestHash, true, entries);
    }

    private List<RepositoryContentEntry> parseEntries(Path repository, byte[] output) throws IOException {
        String records = new String(output, StandardCharsets.UTF_8);
        List<RepositoryContentEntry> entries = new ArrayList<>();
        for (String record : splitNul(records)) {
            if (record.isEmpty()) continue;
            int tab = record.indexOf('\t');
            if (tab < 0) throw new IllegalArgumentException("Unexpected git ls-files record");
            String[] metadata = record.substring(0, tab).split(" ");
            if (metadata.length != 3 || !"0".equals(metadata[2]))
                throw new IllegalArgumentException("Unsupported tracked-file stage record: " + record);
            String mode = metadata[0];
            String object = metadata[1];
            String relative = IntakePaths.requireRelative(record.substring(tab + 1), "tracked path");
            Path path = repository.resolve(relative.replace('/', java.io.File.separatorChar)).normalize();
            if (!path.startsWith(repository)) throw new IllegalArgumentException("Tracked path escapes repository");
            byte[] bytes;
            if ("160000".equals(mode)) {
                bytes = object.getBytes(StandardCharsets.UTF_8);
            } else if (Files.isSymbolicLink(path)) {
                bytes = Files.readSymbolicLink(path).toString().getBytes(StandardCharsets.UTF_8);
            } else {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    throw new IllegalArgumentException("Tracked path is not a materialized file: " + relative);
                bytes = Files.readAllBytes(path);
            }
            entries.add(new RepositoryContentEntry(relative, mode, object, bytes.length, Hashing.sha256Hex(bytes)));
        }
        return entries.stream().sorted().toList();
    }

    private List<String> splitNul(String value) {
        List<String> records = new ArrayList<>();
        int start = 0;
        for (int index = 0; index < value.length(); index++) {
            if (value.charAt(index) == '\0') {
                records.add(value.substring(start, index));
                start = index + 1;
            }
        }
        if (start < value.length()) records.add(value.substring(start));
        return records;
    }

    private String gitText(Path repository, Duration timeout, String... arguments) throws IOException {
        ControlledProcessResult result = git(repository, timeout, arguments);
        requireSuccess(result, "git " + String.join(" ", arguments));
        return result.stdout().strip();
    }

    private ControlledProcessResult git(Path repository, Duration timeout, String... arguments) throws IOException {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.add("-c");
        command.add("core.quotepath=false");
        command.add("-c");
        command.add("safe.directory=" + repository);
        command.add("-C");
        command.add(repository.toString());
        command.addAll(List.of(arguments));
        // Status may refresh/replace the index even when the worktree is clean. Inspection of a
        // sealed checkout must preserve physical identity as well as tracked file contents.
        return processes.run(repository, command, Map.of("GIT_OPTIONAL_LOCKS", "0"), timeout);
    }

    private void requireSuccess(ControlledProcessResult result, String operation) {
        if (result.exitCode() != 0)
            throw new IllegalArgumentException(operation + " failed: " + result.stderr().strip());
    }

    private byte[] normalizeLines(byte[] input) {
        return new String(input, StandardCharsets.UTF_8).replace("\r\n", "\n")
                .getBytes(StandardCharsets.UTF_8);
    }
}
