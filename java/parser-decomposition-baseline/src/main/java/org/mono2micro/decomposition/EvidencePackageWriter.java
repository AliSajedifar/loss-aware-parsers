package org.mono2micro.decomposition;

import static org.mono2micro.decomposition.BaselineModel.DECLARED_CALL;
import static org.mono2micro.decomposition.BaselineModel.RECEIVER_DEPENDENCY;

import java.io.Writer;
import java.util.AbstractList;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import org.mono2micro.decomposition.BaselineModel.BaselineInput;
import org.mono2micro.decomposition.BaselineModel.EdgeEvidence;
import org.mono2micro.decomposition.BaselineModel.GraphView;
import org.mono2micro.decomposition.BaselineModel.NodeInfo;
import org.mono2micro.decomposition.BaselineModel.Partition;
import org.mono2micro.decomposition.BaselineModel.SymmetricGraph;
import org.mono2micro.decomposition.PartitionMetricsEngine.AnalysisResult;

final class EvidencePackageWriter {
    static final String FORMAT_VERSION = "decomposition-baseline-evidence-v1";
    static final String WEIGHT_POLICY_VERSION = "origin-preserving-unit-evidence-v1";
    private final GraphMaterializer materializer;
    private final CommunityAlgorithms communities;
    private final PublicationObserver publicationObserver;
    // Symmetrization, per-node incidence, and per-pair grouping are pure functions of a graph
    // view. Recomputing them for every cluster made publication grow with cluster count times
    // edge count; caching them changes no emitted value.
    private final Map<GraphView, SymmetricGraph> symmetrized = new IdentityHashMap<>();
    private final Map<GraphView, ViewIndex> viewIndexes = new IdentityHashMap<>();

    EvidencePackageWriter(GraphMaterializer materializer, CommunityAlgorithms communities) {
        this(materializer, communities, ignored -> {});
    }

    EvidencePackageWriter(
            GraphMaterializer materializer,
            CommunityAlgorithms communities,
            PublicationObserver publicationObserver) {
        this.materializer = materializer;
        this.communities = communities;
        this.publicationObserver = publicationObserver;
    }

    private SymmetricGraph symmetrize(GraphView view) {
        return symmetrized.computeIfAbsent(view, materializer::symmetrize);
    }

    private ViewIndex index(GraphView view) {
        return viewIndexes.computeIfAbsent(view, ViewIndex::new);
    }

    /**
     * Position indexes over one graph view. Every lookup returns edge positions in the view's own
     * edge order, which is ascending edge identifier, so emitted lists keep the order the previous
     * per-edge scans produced.
     */
    private static final class ViewIndex {
        private final List<EdgeEvidence> edges;
        private final Map<String, int[]> incidentPositions = new HashMap<>();
        private final Map<BaselineModel.DirectedPair, List<String>> edgeIdsByPair = new HashMap<>();

        ViewIndex(GraphView view) {
            this.edges = view.evidenceEdges();
            Map<String, List<Integer>> incident = new HashMap<>();
            for (int position = 0; position < edges.size(); position++) {
                EdgeEvidence edge = edges.get(position);
                incident.computeIfAbsent(edge.source(), ignored -> new ArrayList<>()).add(position);
                if (!edge.source().equals(edge.target())) {
                    incident.computeIfAbsent(edge.target(), ignored -> new ArrayList<>()).add(position);
                }
                edgeIdsByPair.computeIfAbsent(
                        new BaselineModel.DirectedPair(edge.source(), edge.target()),
                        ignored -> new ArrayList<>()).add(edge.edgeId());
            }
            incident.forEach((node, positions) -> {
                int[] values = new int[positions.size()];
                for (int index = 0; index < values.length; index++) values[index] = positions.get(index);
                incidentPositions.put(node, values);
            });
            edgeIdsByPair.replaceAll((pair, ids) -> ids.stream().sorted().toList());
        }

        /** Edges incident to any member, in ascending edge identifier order. */
        List<EdgeEvidence> incident(Collection<String> members) {
            int total = 0;
            for (String member : members) {
                int[] positions = incidentPositions.get(member);
                if (positions != null) total += positions.length;
            }
            int[] merged = new int[total];
            int next = 0;
            for (String member : members) {
                int[] positions = incidentPositions.get(member);
                if (positions == null) continue;
                System.arraycopy(positions, 0, merged, next, positions.length);
                next += positions.length;
            }
            Arrays.sort(merged);
            List<EdgeEvidence> result = new ArrayList<>(merged.length);
            int previous = -1;
            for (int position : merged) {
                if (position == previous) continue;
                previous = position;
                result.add(edges.get(position));
            }
            return result;
        }

        List<String> edgeIds(BaselineModel.DirectedPair pair) {
            return edgeIdsByPair.getOrDefault(pair, List.of());
        }
    }

    PackageSummary write(
            Path outputInput,
            BaselineInput input,
            Map<String, GraphView> views,
            List<Partition> partitions,
            AnalysisResult analysis,
            String executableHash,
            int expectedNodeCount) throws Exception {
        Path output = outputInput.toAbsolutePath().normalize();
        if (Files.exists(output)) throw new IllegalArgumentException("Create-once output already exists: " + output);
        Path parent = output.getParent();
        if (parent == null) throw new IllegalArgumentException("Output has no parent: " + output);
        Files.createDirectories(parent);
        Path workRoot = parent.resolve(".work").normalize();
        if (!workRoot.startsWith(parent)) throw new IllegalArgumentException("Unsafe publication work root");
        Files.createDirectories(workRoot);
        String workName = "decomposition-publication-" + BaselineJson.sha256(
                output.toString().getBytes(StandardCharsets.UTF_8)).substring(0, 16);
        Path staging = workRoot.resolve(workName).normalize();
        if (!staging.startsWith(workRoot)) throw new IllegalArgumentException("Unsafe publication staging root");
        if (Files.exists(staging)) throw new IllegalArgumentException("Publication staging root already exists: " + staging);

        try {
            PackageSummary staged = writeUnpublished(staging, input, views, partitions, analysis,
                    executableHash, expectedNodeCount);
            try {
                Files.move(staging, output, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                throw new IllegalStateException("Atomic decomposition publication is not supported", unsupported);
            }
            deleteIfEmpty(workRoot);
            deleteIfEmpty(workRoot.getParent().resolve(".work"));
            return new PackageSummary(staged.partitionCount(), staged.clusterRecordCount(), output,
                    staged.checksumHash());
        } catch (Exception failure) {
            deleteTree(staging);
            deleteIfEmpty(workRoot);
            throw failure;
        }
    }

    private PackageSummary writeUnpublished(
            Path output,
            BaselineInput input,
            Map<String, GraphView> views,
            List<Partition> partitions,
            AnalysisResult analysis,
            String executableHash,
            int expectedNodeCount) throws Exception {

        Map<String, NodeInfo> nodes = new TreeMap<>();
        input.nodes().forEach(node -> nodes.put(node.id(), node));

        // The published record order is ascending cluster identifier. Cluster identifiers depend
        // only on a partition identifier and its member identifiers, so the whole order is known
        // before any evidence is built and each record can be serialised and released instead of
        // retaining every record until the end. Cluster identifiers are unique across the matrix
        // because a partition identifier binds its algorithm, seed, resolution and view, and a
        // partition's clusters are disjoint.
        List<ClusterKey> ordered = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Partition partition : partitions) {
            for (List<String> members : partition.clusters()) {
                String clusterId = PartitionGenerator.clusterId(partition.id(), members);
                if (!seen.add(clusterId)) {
                    throw new IllegalStateException("Duplicate candidate cluster identifier: " + clusterId);
                }
                ordered.add(new ClusterKey(clusterId, partition, members));
            }
        }
        ordered.sort(Comparator.comparing(ClusterKey::clusterId));

        Map<String, Object> manifest = manifest(input, views, partitions, ordered.size(), executableHash,
                expectedNodeCount);
        Map<String, Object> metricsFile = new TreeMap<>();
        metricsFile.put("cluster_metrics", analysis.clusterMetrics());
        metricsFile.put("composite_score", "PROHIBITED_NOT_EMITTED");
        metricsFile.put("format_version", FORMAT_VERSION);
        metricsFile.put("partition_metrics", analysis.partitionMetrics());
        metricsFile.put("typed_edge_origins_preserved", true);
        Map<String, Object> comparisonFile = new TreeMap<>(analysis.partitionComparison());
        comparisonFile.put("deterministic_repeatability", Map.of(
                "exact_value_repeatability_verified", true,
                "partition_count", partitions.size(),
                "scope", "SECOND_IN_PROCESS_GENERATION_OF_ALL_CONTROLS_AND_SEEDED_COMMUNITY_RUNS"));
        comparisonFile.put("format_version", FORMAT_VERSION);
        comparisonFile.put("no_partition_selected", true);
        comparisonFile.put("stability_interpretation", "DESCRIPTIVE_NOT_CORRECTNESS");

        Files.createDirectories(output.getParent());
        Files.createDirectory(output);
        BaselineJson.writePrettyCreateOnce(output.resolve("baseline-manifest.json"), manifest);
        publicationObserver.afterFile("baseline-manifest.json");
        writeClusterRecords(output, views, analysis, nodes, ordered);
        publicationObserver.afterFile("candidate-clusters.jsonl");
        publicationObserver.afterFile("cluster-evidence.jsonl");
        BaselineJson.writePrettyCreateOnce(output.resolve("cluster-metrics.json"), metricsFile);
        publicationObserver.afterFile("cluster-metrics.json");
        BaselineJson.writePrettyCreateOnce(output.resolve("partition-comparison.json"), comparisonFile);
        publicationObserver.afterFile("partition-comparison.json");
        writeChecksums(output);
        publicationObserver.afterFile("SHA256SUMS");
        return new PackageSummary(partitions.size(), ordered.size(), output,
                BaselineJson.sha256(output.resolve("SHA256SUMS")));
    }

    /**
     * Streams the candidate cluster and cluster evidence lines. Both files carry one record per
     * candidate cluster in the same ascending cluster identifier order, so a single pass emits
     * both and no record survives its own line.
     */
    private void writeClusterRecords(
            Path output,
            Map<String, GraphView> views,
            AnalysisResult analysis,
            Map<String, NodeInfo> nodes,
            List<ClusterKey> ordered) throws Exception {
        Path clusters = output.resolve("candidate-clusters.jsonl");
        Path evidences = output.resolve("cluster-evidence.jsonl");
        try (Writer clusterOut = Files.newBufferedWriter(clusters, StandardCharsets.UTF_8,
                     StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
             Writer evidenceOut = Files.newBufferedWriter(evidences, StandardCharsets.UTF_8,
                     StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            for (ClusterKey key : ordered) {
                Partition partition = key.partition();
                List<String> members = key.members();
                String clusterId = key.clusterId();
                GraphView view = views.get(partition.assignment().graphView());
                Map<String, Object> metrics = analysis.clusterMetrics().get(clusterId);
                List<EdgeEvidence> contributing = index(view).incident(members);
                Map<String, Object> explanation = membershipExplanation(partition, view, members, clusterId);

                Map<String, Object> cluster = new TreeMap<>();
                cluster.put("algorithm_assignment", partition.assignment());
                cluster.put("candidate_grouping_not_service_boundary", true);
                cluster.put("cluster_id", clusterId);
                cluster.put("contributing_edge_ids", lazyMap(contributing, EdgeEvidence::edgeId));
                cluster.put("edge_origins", contributing.stream().map(EdgeEvidence::origin)
                        .collect(java.util.stream.Collectors.toCollection(TreeSet::new)));
                cluster.put("member_qualified_names", lazyMap(members, id -> nodes.get(id).qualifiedName()));
                cluster.put("member_stable_type_ids", members);
                cluster.put("metrics", metrics);
                cluster.put("partition_id", partition.id());
                cluster.put("source_evidence", lazyMap(members, id -> Map.of(
                        "qualified_name", nodes.get(id).qualifiedName(),
                        "source_evidence", nodes.get(id).sourceEvidence(),
                        "stable_type_id", id)));
                clusterOut.write(BaselineJson.JSON.writeValueAsString(Map.copyOf(cluster)));
                clusterOut.write('\n');

                Map<String, Object> evidence = new TreeMap<>();
                evidence.put("algorithm_assignment", partition.assignment());
                evidence.put("cluster_id", clusterId);
                evidence.put("edge_evidence", lazyMap(contributing, this::edgeEvidence));
                evidence.put("membership_explanation", explanation);
                evidence.put("member_source_evidence", lazyMap(members, id -> Map.of(
                        "declaration_kind", nodes.get(id).declarationKind(),
                        "package_label_non_authoritative", nodes.get(id).packageLabel(),
                        "qualified_name", nodes.get(id).qualifiedName(),
                        "source_evidence", nodes.get(id).sourceEvidence(),
                        "stable_type_id", id)));
                evidence.put("partition_id", partition.id());
                evidenceOut.write(BaselineJson.JSON.writeValueAsString(Map.copyOf(evidence)));
                evidenceOut.write('\n');
            }
        }
    }

    private record ClusterKey(String clusterId, Partition partition, List<String> members) {}

    private Map<String, Object> manifest(
            BaselineInput input,
            Map<String, GraphView> views,
            List<Partition> partitions,
            int clusterRecordCount,
            String executableHash,
            int expectedNodeCount) throws Exception {
        Map<String, Object> graphViews = new TreeMap<>();
        views.forEach((id, view) -> graphViews.put(id, graphViewManifest(view)));
        Map<String, Object> algorithms = new TreeMap<>();
        algorithms.put("LEIDEN", Map.of(
                "library", "Mono2Micro internal replay library",
                "version", CommunityAlgorithms.LEIDEN_VERSION));
        algorithms.put("LOUVAIN", Map.of(
                "library", "Mono2Micro internal replay library",
                "version", CommunityAlgorithms.LOUVAIN_VERSION));
        algorithms.put("SCC", Map.of("library", "Mono2Micro deterministic controls", "version",
                partitions.stream().filter(p -> p.assignment().algorithm().equals("SCC")).findFirst()
                        .orElseThrow().assignment().algorithmVersion()));
        algorithms.put("WCC", Map.of("library", "Mono2Micro deterministic controls", "version",
                partitions.stream().filter(p -> p.assignment().algorithm().equals("WCC")).findFirst()
                        .orElseThrow().assignment().algorithmVersion()));

        Map<String, Object> configuration = new TreeMap<>();
        configuration.put("community_graph_views", PartitionGenerator.COMMUNITY_VIEWS);
        configuration.put("community_objective", CommunityAlgorithms.OBJECTIVE);
        configuration.put("community_ordering", partitions.stream()
                .filter(partition -> partition.assignment().algorithm().equals("LOUVAIN"))
                .findFirst().orElseThrow().assignment().ordering());
        configuration.put("community_parameters", partitions.stream()
                .filter(partition -> partition.assignment().algorithm().equals("LOUVAIN"))
                .findFirst().orElseThrow().assignment().configuration());
        configuration.put("community_symmetrization_by_strength", Map.of(
                "BINARY_PAIR_PRESENCE", "S_UV_EQUALS_ONE_WHEN_EITHER_DIRECTION_PRESENT",
                "VALIDATED_SOURCE_OCCURRENCE_COUNT", "S_UV_EQUALS_DIRECTED_UV_PLUS_DIRECTED_VU"));
        configuration.put("control_graph_views", List.of("declared_binary", "architectural_binary"));
        configuration.put("resolutions", PartitionGenerator.RESOLUTIONS);
        configuration.put("seeds", PartitionGenerator.SEEDS);
        configuration.put("stable_node_order", input.nodes().stream().map(NodeInfo::id).toList());
        configuration.put("weight_policy_version", WEIGHT_POLICY_VERSION);
        String configurationHash = BaselineJson.sha256(BaselineJson.JSON.writeValueAsBytes(configuration));

        Map<String, Object> environment = new TreeMap<>();
        environment.put("default_charset", Charset.defaultCharset().name());
        environment.put("default_locale", Locale.getDefault().toLanguageTag());
        environment.put("default_timezone", TimeZone.getDefault().getID());
        environment.put("java_runtime_version", System.getProperty("java.runtime.version"));
        environment.put("java_vendor", System.getProperty("java.vendor"));
        environment.put("java_version", System.getProperty("java.version"));
        environment.put("os_arch", System.getProperty("os.arch"));
        environment.put("os_name", System.getProperty("os.name"));
        environment.put("os_version", System.getProperty("os.version"));

        Map<String, Object> manifest = new TreeMap<>();
        manifest.put("algorithm_versions", algorithms);
        manifest.put("canonical_bundle_sha256", input.authority().canonicalBundleHash());
        manifest.put("candidate_cluster_record_count", clusterRecordCount);
        manifest.put("configuration", configuration);
        manifest.put("configuration_sha256", configurationHash);
        manifest.put("edge_origin_counts", input.authority().edgeOriginCounts());
        manifest.put("execution_environment", environment);
        manifest.put("executable_sha256", executableHash);
        manifest.put("expected_local_type_count", expectedNodeCount);
        manifest.put("format_version", FORMAT_VERSION);
        manifest.put("graph_file_sha256", input.authority().graphHashes());
        manifest.put("graph_views", graphViews);
        manifest.put("input_artifact_root", input.authority().projectionRoot());
        manifest.put("input_counts", input.authority().inputCounts());
        manifest.put("input_validation", input.authority().validation());
        manifest.put("node_universe_sha256", input.authority().nodeUniverseHash());
        manifest.put("no_best_partition_selected", true);
        manifest.put("no_composite_score", true);
        manifest.put("package_features_used", false);
        manifest.put("partition_count", partitions.size());
        manifest.put("projection_sha256", input.authority().projectionHash());
        manifest.put("repeatability", Map.of(
                "exact_value_repeatability_verified", true,
                "scope", "ALL_PARTITIONS_AND_ANALYSIS_REGENERATED_IN_PROCESS",
                "separate_output_byte_comparison", "REQUIRED_FOR_RELEASE_VERIFICATION"));
        manifest.put("schema_version", input.authority().schemaVersion());
        manifest.put("subject_repository_commit", input.authority().subjectCommit());
        return Map.copyOf(manifest);
    }

    private Map<String, Object> graphViewManifest(GraphView view) {
        ViewIndex index = index(view);
        List<Map<String, Object>> directedPairs = view.directedWeights().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> Map.<String, Object>of(
                        "contributing_edge_ids", index.edgeIds(entry.getKey()),
                        "edge_origin_occurrences", view.directedOriginCounts().get(entry.getKey()),
                        "source_type_id", entry.getKey().source(),
                        "strength", entry.getValue(),
                        "target_type_id", entry.getKey().target())).toList();
        boolean communityAdapter = PartitionGenerator.COMMUNITY_VIEWS.contains(view.id());
        List<Map<String, Object>> symmetricPairs = new ArrayList<>();
        if (communityAdapter) {
            SymmetricGraph symmetric = symmetrize(view);
            for (int first = 0; first < symmetric.size(); first++) {
                for (int second = first + 1; second < symmetric.size(); second++) {
                    double strength = symmetric.weight(first, second);
                    if (strength <= 0) continue;
                    symmetricPairs.add(Map.of(
                            "first_type_id", symmetric.labels().get(first),
                            "second_type_id", symmetric.labels().get(second),
                            "strength", strength));
                }
            }
        }
        Map<String, Object> result = new TreeMap<>();
        result.put("channel", view.channel());
        result.put("directed_pair_count", view.directedWeights().size());
        result.put("directed_pairs", directedPairs);
        result.put("direction_preserved", true);
        result.put("edge_origin_preserved", true);
        result.put("node_count", view.nodes().size());
        result.put("occurrence_evidence_count", view.evidenceEdges().size());
        result.put("self_edge_count", view.evidenceEdges().stream().filter(EdgeEvidence::selfEdge).count());
        result.put("strength", view.strength());
        result.put("symmetrized_for_community", communityAdapter);
        result.put("symmetrized_pairs", symmetricPairs);
        result.put("symmetrization_rule", !communityAdapter ? "NOT_USED_BY_COMMUNITY_BASELINE"
                : "BINARY_PAIR_PRESENCE".equals(view.strength())
                        ? "S_UV_EQUALS_ONE_WHEN_EITHER_DIRECTION_PRESENT"
                        : "S_UV_EQUALS_DIRECTED_UV_PLUS_DIRECTED_VU");
        return Map.copyOf(result);
    }

    private Map<String, Object> membershipExplanation(
            Partition partition, GraphView view, List<String> members, String clusterId) {
        if (partition.assignment().algorithm().equals("WCC") || partition.assignment().algorithm().equals("SCC")) {
            return Map.of(
                    "algorithm", partition.assignment().algorithm(),
                    "cluster_id", clusterId,
                    "control_evidence", partition.controlEvidence(),
                    "members", members);
        }
        SymmetricGraph symmetric = symmetrize(view);
        PartitionReplay replay = replay(partition, symmetric);
        double currentObjective = replay.objective();
        ViewIndex index = index(view);
        List<Map<String, Object>> memberExplanations = lazyMap(members, member -> {
            Map<String, List<EdgeEvidence>> byCluster = new TreeMap<>();
            for (EdgeEvidence edge : index.incident(List.of(member))) {
                if (!edge.source().equals(member) && !edge.target().equals(member)) continue;
                String other = edge.source().equals(member) ? edge.target() : edge.source();
                String otherCluster = partition.membership().get(other);
                byCluster.computeIfAbsent(otherCluster, ignored -> new ArrayList<>()).add(edge);
            }
            List<Map<String, Object>> attachments = new ArrayList<>();
            for (Map.Entry<String, List<EdgeEvidence>> entry : byCluster.entrySet()) {
                attachments.add(Map.of(
                        "cluster_id", entry.getKey(),
                        "declared_call_occurrences", entry.getValue().stream()
                                .filter(edge -> DECLARED_CALL.equals(edge.origin())).count(),
                        "edge_ids", entry.getValue().stream().map(EdgeEvidence::edgeId).sorted().toList(),
                        "receiver_dependency_occurrences", entry.getValue().stream()
                                .filter(edge -> RECEIVER_DEPENDENCY.equals(edge.origin())).count()));
            }
            Comparator<Map<String, Object>> alternativeOrder = Comparator.<Map<String, Object>, Double>comparing(
                    row -> (Double) row.get("objective_delta_for_single_node_move")).reversed()
                    .thenComparing(row -> row.get("cluster_id").toString());
            Map<String, Object> strongest = null;
            for (int target = 0; target < partition.clusters().size(); target++) {
                String targetId = replay.clusterIds().get(target);
                if (targetId.equals(clusterId)) continue;
                double moved = communities.movedNodeModularity(symmetric, replay.assignment(),
                        partition.clusters(), member, target, partition.assignment().resolution());
                Map<String, Object> alternative = Map.of(
                        "cluster_id", targetId,
                        "objective_delta_for_single_node_move", moved - currentObjective);
                if (strongest == null || alternativeOrder.compare(alternative, strongest) < 0) {
                    strongest = alternative;
                }
            }
            Map<String, Object> explanation = new TreeMap<>();
            explanation.put("assigned_cluster_id", clusterId);
            explanation.put("attachments_by_cluster", attachments);
            explanation.put("member_stable_type_id", member);
            explanation.put("objective_value", currentObjective);
            explanation.put("strongest_alternative_attachment", strongest == null ? Map.of(
                    "status", "NO_ALTERNATIVE_CLUSTER") : strongest);
            return Map.copyOf(explanation);
        });
        return Map.of(
                "algorithm", partition.assignment().algorithm(),
                "members", memberExplanations,
                "replay_configuration", partition.assignment(),
                "run_evidence", partition.controlEvidence());
    }

    /**
     * Per-partition replay state. The partition objective, its index-space assignment and its
     * cluster identifiers are pure functions of the partition and its symmetrized view, and were
     * previously recomputed for every cluster and every alternative attachment.
     */
    private record PartitionReplay(double objective, int[] assignment, List<String> clusterIds) {}

    private final Map<String, PartitionReplay> replays = new HashMap<>();

    private PartitionReplay replay(Partition partition, SymmetricGraph symmetric) {
        return replays.computeIfAbsent(partition.id(), ignored -> new PartitionReplay(
                communities.modularity(symmetric, partition.clusters(),
                        partition.assignment().resolution()),
                communities.clusterAssignment(symmetric, partition.clusters()),
                partition.clusters().stream()
                        .map(cluster -> PartitionGenerator.clusterId(partition.id(), cluster)).toList()));
    }

    private Map<String, Object> edgeEvidence(EdgeEvidence edge) {
        Map<String, Object> result = new TreeMap<>();
        result.put("caller_executable_id", edge.callerExecutableId());
        result.put("declared_target_descriptor", edge.declaredTargetDescriptor());
        result.put("declared_target_status", edge.declaredTargetStatus());
        result.put("edge_id", edge.edgeId());
        result.put("edge_origin", edge.origin());
        result.put("exact_source_slice", edge.exactSourceSlice());
        result.put("invocation_site_id", edge.invocationSiteId());
        result.put("native_evidence_reference", edge.nativeEvidenceReference());
        if (edge.receiverProvenance() != null) result.put("receiver_provenance", edge.receiverProvenance());
        if (edge.receiverReason() != null) result.put("receiver_reason", edge.receiverReason());
        result.put("source_edge_id", edge.sourceEdgeId());
        result.put("source_file_id", edge.sourceFileId());
        result.put("source_file_path", edge.sourceFilePath());
        result.put("source_span", edge.sourceSpan());
        result.put("source_type_id", edge.source());
        result.put("target_type_id", edge.target());
        return Map.copyOf(result);
    }

    /** Maps one element at a time during Jackson serialization instead of retaining a payload list. */
    private static <S, T> List<T> lazyMap(List<S> source, Function<? super S, ? extends T> mapper) {
        return new AbstractList<>() {
            @Override public T get(int index) { return mapper.apply(source.get(index)); }
            @Override public int size() { return source.size(); }
        };
    }

    private void writeChecksums(Path output) throws Exception {
        List<Path> files;
        try (var stream = Files.list(output)) {
            files = stream.filter(Files::isRegularFile)
                    .filter(path -> !path.getFileName().toString().equals("SHA256SUMS"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString())).toList();
        }
        List<String> rows = new ArrayList<>();
        for (Path file : files) rows.add(BaselineJson.sha256(file) + "  " + file.getFileName());
        Files.writeString(output.resolve("SHA256SUMS"), String.join("\n", rows) + "\n",
                StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private static void deleteTree(Path root) throws Exception {
        if (root == null || !Files.exists(root)) return;
        try (var walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }

    private static void deleteIfEmpty(Path directory) throws Exception {
        if (directory == null || !Files.isDirectory(directory)) return;
        try (var children = Files.list(directory)) {
            if (children.findAny().isEmpty()) Files.deleteIfExists(directory);
        }
    }

    @FunctionalInterface
    interface PublicationObserver {
        void afterFile(String relativePath) throws Exception;
    }

    record PackageSummary(int partitionCount, int clusterRecordCount, Path outputRoot, String checksumHash) {}
}
