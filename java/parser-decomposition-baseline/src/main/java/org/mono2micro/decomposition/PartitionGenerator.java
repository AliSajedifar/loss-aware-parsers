package org.mono2micro.decomposition;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.mono2micro.decomposition.BaselineModel.AlgorithmAssignment;
import org.mono2micro.decomposition.BaselineModel.GraphView;
import org.mono2micro.decomposition.BaselineModel.Partition;
import org.mono2micro.decomposition.BaselineModel.SymmetricGraph;

final class PartitionGenerator {
    static final List<Long> SEEDS = List.of(7L, 19L, 43L);
    static final List<Double> RESOLUTIONS = List.of(0.5, 1.0, 1.5);
    static final List<String> COMMUNITY_VIEWS = List.of(
            "declared_binary", "declared_occurrence", "architectural_binary", "architectural_occurrence");
    private static final String ORDERING = "STABLE_TYPE_ID_ASC_THEN_SEEDED_FISHER_YATES_PER_SWEEP";
    private static final String WCC_VERSION = "mono2micro-wcc-breadth-first-control-1.0.0";
    private static final String SCC_VERSION = "mono2micro-scc-kosaraju-control-1.0.0";

    private final GraphMaterializer graphs;
    private final CommunityAlgorithms communities;

    PartitionGenerator(GraphMaterializer graphs, CommunityAlgorithms communities) {
        this.graphs = graphs;
        this.communities = communities;
    }

    List<Partition> generate(Map<String, GraphView> views) {
        List<Partition> result = new ArrayList<>();
        for (String prefix : List.of("declared", "architectural")) {
            GraphView view = views.get(prefix + "_binary");
            GraphMaterializer.ComponentResult weak = graphs.weakComponents(view);
            result.add(partition("WCC", WCC_VERSION, view, null, null, null,
                    null, weak.clusters(), Map.of(
                            "component_semantics", "WEAKLY_CONNECTED_COMPONENTS_ON_UNDIRECTED_BINARY_PROJECTION",
                            "evidence", weak.evidence())));
            GraphMaterializer.ComponentResult strong = graphs.strongComponents(view);
            result.add(partition("SCC", SCC_VERSION, view, null, null, null,
                    null, strong.clusters(), Map.of(
                            "component_semantics", "STRONGLY_CONNECTED_COMPONENTS_ON_DIRECTED_BINARY_GRAPH",
                            "evidence", strong.evidence())));
        }

        for (String viewId : COMMUNITY_VIEWS) {
            GraphView view = views.get(viewId);
            SymmetricGraph symmetric = graphs.symmetrize(view);
            for (double resolution : RESOLUTIONS) {
                for (long seed : SEEDS) {
                    CommunityAlgorithms.AlgorithmResult louvain = communities.louvain(symmetric, seed, resolution);
                    result.add(partition("LOUVAIN", CommunityAlgorithms.LOUVAIN_VERSION, view,
                            seed, resolution, CommunityAlgorithms.OBJECTIVE, louvain.objectiveValue(),
                            louvain.clusters(), Map.of("levels", louvain.levels())));
                    CommunityAlgorithms.AlgorithmResult leiden = communities.leiden(symmetric, seed, resolution);
                    result.add(partition("LEIDEN", CommunityAlgorithms.LEIDEN_VERSION, view,
                            seed, resolution, CommunityAlgorithms.OBJECTIVE, leiden.objectiveValue(),
                            leiden.clusters(), Map.of("levels", leiden.levels())));
                }
            }
        }
        validateCompleteness(result, views.values().iterator().next().nodes());
        return List.copyOf(result);
    }

    private Partition partition(
            String algorithm,
            String version,
            GraphView view,
            Long seed,
            Double resolution,
            String objective,
            Double objectiveValue,
            List<List<String>> clusters,
            Map<String, Object> evidence) {
        Map<String, Object> configuration = new TreeMap<>();
        configuration.put("direction_retained_for_metrics", true);
        configuration.put("edge_origin_retained", true);
        configuration.put("package_features_used", false);
        configuration.put("self_edges_in_objective", false);
        configuration.put("symmetrization", algorithm.equals("WCC")
                ? "BINARY_UNDIRECTED_REACHABILITY"
                : algorithm.equals("SCC") ? "NONE_DIRECTED"
                : "BINARY_PAIR_PRESENCE".equals(view.strength())
                        ? "S_UV_EQUALS_ONE_WHEN_EITHER_DIRECTION_PRESENT"
                        : "S_UV_EQUALS_DIRECTED_UV_PLUS_DIRECTED_VU");
        configuration.put("tie_break", "LEXICOGRAPHIC_COMMUNITY_MEMBER_STABLE_IDS");
        configuration.put("termination", "NO_OBJECTIVE_IMPROVING_MOVE_ABOVE_1E-12");
        AlgorithmAssignment assignment = new AlgorithmAssignment(algorithm, version, view.id(), seed,
                resolution, objective, objectiveValue, ORDERING, Map.copyOf(configuration));
        List<String> identity = new ArrayList<>();
        identity.add(algorithm);
        identity.add(version);
        identity.add(view.id());
        identity.add(seed == null ? "NONE" : Long.toString(seed));
        identity.add(resolution == null ? "NONE" : Double.toString(resolution));
        clusters.forEach(cluster -> identity.add(String.join("\u0000", cluster)));
        String id = "partition:" + BaselineJson.stableHash(identity);
        Map<String, String> membership = new TreeMap<>();
        for (List<String> cluster : clusters) {
            String clusterId = clusterId(id, cluster);
            cluster.forEach(node -> membership.put(node, clusterId));
        }
        return new Partition(id, assignment, clusters, Map.copyOf(membership), evidence);
    }

    static String clusterId(String partitionId, List<String> members) {
        List<String> identity = new ArrayList<>();
        identity.add(partitionId);
        identity.addAll(members.stream().sorted().toList());
        return "cluster:" + BaselineJson.stableHash(identity);
    }

    private void validateCompleteness(List<Partition> partitions, List<String> expectedNodes) {
        for (Partition partition : partitions) {
            Map<String, Integer> counts = new LinkedHashMap<>();
            partition.clusters().stream().flatMap(List::stream).forEach(node -> counts.merge(node, 1, Integer::sum));
            if (!counts.keySet().equals(new java.util.TreeSet<>(expectedNodes))
                    || counts.values().stream().anyMatch(count -> count != 1)) {
                throw new IllegalStateException("Partition is incomplete or duplicates a node: " + partition.id());
            }
        }
    }
}
