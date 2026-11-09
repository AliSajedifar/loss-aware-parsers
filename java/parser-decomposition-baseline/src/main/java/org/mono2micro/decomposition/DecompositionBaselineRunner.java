package org.mono2micro.decomposition;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.mono2micro.decomposition.BaselineModel.BaselineInput;
import org.mono2micro.decomposition.BaselineModel.GraphView;
import org.mono2micro.decomposition.BaselineModel.Partition;
import org.mono2micro.decomposition.EvidencePackageWriter.PackageSummary;
import org.mono2micro.decomposition.PartitionMetricsEngine.AnalysisResult;

/** Command-line entry point for the read-only Stage 7 decomposition baseline. */
public final class DecompositionBaselineRunner {
    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            throw new IllegalArgumentException(
                    "Expected <validated-receiver-projection-root> <create-once-output-root> <expected-type-count>");
        }
        int expectedTypeCount = Integer.parseInt(args[2]);
        PackageSummary summary = new DecompositionBaselineRunner().run(
                Path.of(args[0]), Path.of(args[1]), expectedTypeCount);
        System.out.println("DECOMPOSITION_BASELINE_SUCCESS");
        System.out.println("OUTPUT_ROOT " + summary.outputRoot());
        System.out.println("PARTITIONS " + summary.partitionCount());
        System.out.println("CLUSTER_RECORDS " + summary.clusterRecordCount());
        System.out.println("ALGORITHMS WCC,SCC,LOUVAIN,LEIDEN");
        System.out.println("SHA256SUMS_SHA256 " + summary.checksumHash());
    }

    PackageSummary run(Path projectionRoot, Path outputRoot, int expectedTypeCount) throws Exception {
        BaselineInput input = new ProjectionInputLoader().load(projectionRoot, expectedTypeCount);
        GraphMaterializer materializer = new GraphMaterializer();
        Map<String, GraphView> views = materializer.materialize(input.nodes(), input.edges());
        CommunityAlgorithms communities = new CommunityAlgorithms();
        PartitionGenerator generator = new PartitionGenerator(materializer, communities);

        // Two complete independent in-process generations are still produced and still compared
        // byte for byte, but the first is serialised and released before the second is generated,
        // so only one generation is resident at a time. The comparison covers every partition and
        // every analysis value the package writer consumes, so publishing the second generation
        // publishes the same bytes the first would have.
        Path work = outputRoot.toAbsolutePath().normalize().getParent().resolve(".work")
                .resolve("decomposition-repeatability-"
                        + Integer.toUnsignedString(outputRoot.toString().hashCode(), 16));
        Files.createDirectories(work);
        Path first = Files.createTempFile(work, "first-", ".json");
        Path second = null;
        try {
            serializeGeneration(first, generator, new PartitionMetricsEngine(), input, views);
            second = Files.createTempFile(work, "second-", ".json");
            List<Partition> partitions = generator.generate(views);
            PartitionMetricsEngine metrics = new PartitionMetricsEngine();
            AnalysisResult analysis = metrics.analyze(input, views, partitions);
            writeSerialized(second, Map.of("analysis", analysis, "partitions", partitions));
            if (Files.mismatch(first, second) != -1L) {
                throw new IllegalStateException("Repeated in-process decomposition output differs");
            }
            Files.deleteIfExists(second);
            second = null;
            Files.deleteIfExists(first);

            String executableHash = BaselineJson.executableHash(DecompositionBaselineRunner.class);
            return new EvidencePackageWriter(materializer, communities).write(
                    outputRoot, input, views, partitions, analysis, executableHash, expectedTypeCount);
        } finally {
            if (second != null) Files.deleteIfExists(second);
            Files.deleteIfExists(first);
            deleteIfEmpty(work);
            deleteIfEmpty(work.getParent());
        }
    }

    private void serializeGeneration(
            Path target,
            PartitionGenerator generator,
            PartitionMetricsEngine metrics,
            BaselineInput input,
            Map<String, GraphView> views) throws Exception {
        List<Partition> partitions = generator.generate(views);
        AnalysisResult analysis = metrics.analyze(input, views, partitions);
        writeSerialized(target, Map.of("analysis", analysis, "partitions", partitions));
    }

    private static void writeSerialized(Path target, Object value) throws Exception {
        try (var output = new java.io.BufferedOutputStream(Files.newOutputStream(target))) {
            BaselineJson.JSON.writeValue(output, value);
        }
    }

    private static void deleteIfEmpty(Path directory) throws Exception {
        if (directory == null || !Files.isDirectory(directory)) return;
        try (var children = Files.list(directory)) {
            if (children.findAny().isEmpty()) Files.deleteIfExists(directory);
        }
    }

    static void requireSerializedValuesEqual(Object firstValue, Object secondValue) throws Exception {
        Path first = Files.createTempFile("mono2micro-decomposition-repeatability-first-", ".json");
        Path second = null;
        try {
            second = Files.createTempFile("mono2micro-decomposition-repeatability-second-", ".json");
            writeSerialized(first, firstValue);
            writeSerialized(second, secondValue);
            if (Files.mismatch(first, second) != -1L) {
                throw new IllegalStateException("Repeated in-process decomposition output differs");
            }
        } finally {
            if (second != null) Files.deleteIfExists(second);
            Files.deleteIfExists(first);
        }
    }
}
