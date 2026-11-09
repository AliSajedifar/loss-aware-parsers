package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.orchestration.AnalysisResult;
import org.mono2micro.parser.orchestration.ExecutionReport;
import org.mono2micro.parser.serialization.BundleSerializer;

/** Test-only lookup of the exact reviewed fixture slice; no research/Git-common-directory fallback. */
final class PublicOracleFixtures {
    private static final String AUTHORITY = "java-parser-v2-oracle-successors-v2-authority.json";
    public static final Map<String, String> PINNED_HASHES = Map.of(
            "reconciliation-approval.json", "24d9ee21a2e8a178c8bd5cd884fe0d8d7dc462a7877a7a4165011ee9ab204d31",
            "package/package-index.json", "1bd79b3059dfa9c2f3eb0261768f0b0c131b201248c7afc61879598a32d84e14",
            AUTHORITY, "2a3d99ccbb7eb8e971ac23460b31047647af4e5bb4b39a160b5e72e38f023ecc",
            "b02-owner-decision.json", "09cf4e43c377687e0f3943c6dac99426465b38e9da6cd5f78034507d1702edb9",
            "package/proposals/b02-controlled-topology.json", "85d51d87778266c8531ebde7da31d8c3bd2cb49481690dfaecf3949d22c9f301");

    private final Path publicationRoot;
    private PublicOracleFixtures(Path root) { publicationRoot = root; }
    static PublicOracleFixtures current() {
        try {
            var url = PublicOracleFixtures.class.getResource("/public-oracle/package/package-index.json");
            if (url == null || !url.getProtocol().equals("file"))
                throw new IOException("Public oracle test resources are unavailable");
            return open(Path.of(url.toURI()).getParent().getParent());
        } catch (Exception failure) { throw new IllegalStateException("Public oracle fixtures unavailable", failure); }
    }
    static PublicOracleFixtures open(Path root) throws IOException {
        var selected = new PublicOracleFixtures(root.toAbsolutePath().normalize());
        selected.validate();
        return selected;
    }
    Path packageRoot() { return publicationRoot.resolve("package"); }
    private void validate() throws IOException {
        for (var pin : PINNED_HASHES.entrySet()) check(publicationRoot.resolve(pin.getKey()), pin.getValue());
        JsonNode index = new ObjectMapper().readTree(packageRoot().resolve("package-index.json").toFile());
        Set<String> expected = new TreeSet<>();
        var members = index.path("members").fields();
        while (members.hasNext()) {
            var member = members.next();
            if (!member.getKey().startsWith("fixtures/")) continue;
            Path file = packageRoot().resolve(member.getKey()).normalize();
            if (!file.startsWith(packageRoot().resolve("fixtures"))) throw new IOException("Unsafe fixture path");
            check(file, member.getValue().asText());
            expected.add(member.getKey());
        }
        Set<String> actual = new TreeSet<>();
        try (var files = Files.walk(packageRoot().resolve("fixtures"))) {
            for (Path file : files.filter(Files::isRegularFile).toList())
                actual.add(packageRoot().relativize(file).toString().replace('\\', '/'));
        }
        if (expected.isEmpty() || !actual.equals(expected)) throw new IOException("Public fixture inventory differs");
    }
    private static void check(Path file, String hash) throws IOException {
        if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)
                || !Hashing.sha256HexOfFile(file).equals(hash)) throw new IOException("Oracle hash mismatch: " + file);
    }
    String reviewer(String fixtureId) throws IOException {
        validate();
        var authority = new ObjectMapper().readTree(publicationRoot.resolve(AUTHORITY).toFile());
        for (var binding : authority.path("fixture_packages")) {
            if (!binding.path("fixture_id").asText().equals(fixtureId)) continue;
            return new ObjectMapper(new com.fasterxml.jackson.dataformat.yaml.YAMLFactory())
                    .readTree(packageRoot().resolve(binding.path("review_file").asText()).toFile())
                    .path("reviewer").asText();
        }
        throw new IOException("Unknown fixture: " + fixtureId);
    }
    public NeutralReferenceInputsV2.Prepared prepare(LoadedFixtureTopology topology) throws IOException {
        validate();
        if (!topology.fixtureRoot().toRealPath().startsWith(packageRoot().resolve("fixtures").toRealPath()))
            throw new IllegalArgumentException("Topology is outside the approved successor package");
        return new NeutralReferenceInputsV2().inspect(topology);
    }

    public FixtureTopologyExecution executeReference(LoadedFixtureTopology topology) throws IOException {
        var prepared = prepare(topology);
        var inputs = new NeutralReferenceInputsV2();
        return new SyntheticFixtureExecutor().executeTopologyWithProviderDecorator(prepared.topology(),
                delegate -> inputs.observations(delegate, prepared));
    }

    public AnalysisResult.Completed executeReference(LoadedSyntheticFixture fixture) throws IOException {
        var execution = executeReference(new SyntheticFixtureLoader().loadTopology(fixture.fixtureRoot(), fixture.variantId()));
        var primary = execution.files().stream().filter(file -> file.relativePath().equals(fixture.sourceRelativePath()))
                .findFirst().orElseThrow().completed();
        var serialized = new BundleSerializer().serialize(execution.bundle());
        return new AnalysisResult.Completed(execution.bundle(), serialized,
                new ExecutionReport(primary.executionId(), primary.startedAt(), Instant.now(),
                        primary.frontendId(), serialized.resultHash()));
    }
}
