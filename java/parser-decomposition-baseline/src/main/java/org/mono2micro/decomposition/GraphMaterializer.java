package org.mono2micro.decomposition;

import static org.mono2micro.decomposition.BaselineModel.DECLARED_CALL;
import static org.mono2micro.decomposition.BaselineModel.RECEIVER_DEPENDENCY;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.mono2micro.decomposition.BaselineModel.DirectedPair;
import org.mono2micro.decomposition.BaselineModel.EdgeEvidence;
import org.mono2micro.decomposition.BaselineModel.GraphView;
import org.mono2micro.decomposition.BaselineModel.NodeInfo;
import org.mono2micro.decomposition.BaselineModel.SymmetricGraph;

final class GraphMaterializer {
    Map<String, GraphView> materialize(List<NodeInfo> nodeRows, List<EdgeEvidence> allEdges) {
        List<String> nodes = nodeRows.stream().map(NodeInfo::id).sorted().toList();
        Map<String, GraphView> result = new LinkedHashMap<>();
        addViews(result, "declared", DECLARED_CALL, nodes, allEdges,
                edge -> DECLARED_CALL.equals(edge.origin()));
        addViews(result, "receiver", RECEIVER_DEPENDENCY, nodes, allEdges,
                edge -> RECEIVER_DEPENDENCY.equals(edge.origin()));
        addViews(result, "architectural", "DECLARED_CALL+RECEIVER_DEPENDENCY", nodes, allEdges,
                ignored -> true);
        return Map.copyOf(result);
    }

    private void addViews(
            Map<String, GraphView> result,
            String prefix,
            String channel,
            List<String> nodes,
            List<EdgeEvidence> allEdges,
            Predicate<EdgeEvidence> accepted) {
        List<EdgeEvidence> evidence = allEdges.stream().filter(accepted)
                .sorted(Comparator.comparing(EdgeEvidence::edgeId)).toList();
        result.put(prefix + "_binary", create(prefix + "_binary", channel, "BINARY_PAIR_PRESENCE",
                nodes, evidence, true));
        result.put(prefix + "_occurrence", create(prefix + "_occurrence", channel,
                "VALIDATED_SOURCE_OCCURRENCE_COUNT", nodes, evidence, false));
    }

    private GraphView create(
            String id,
            String channel,
            String strength,
            List<String> nodes,
            List<EdgeEvidence> edges,
            boolean binary) {
        Map<DirectedPair, Double> directed = new TreeMap<>();
        Map<DirectedPair, Map<String, Long>> origins = new TreeMap<>();
        for (EdgeEvidence edge : edges) {
            DirectedPair pair = new DirectedPair(edge.source(), edge.target());
            if (binary) directed.put(pair, 1.0);
            else directed.merge(pair, 1.0, Double::sum);
            origins.computeIfAbsent(pair, ignored -> new TreeMap<>()).merge(edge.origin(), 1L, Long::sum);
        }
        Map<DirectedPair, Map<String, Long>> immutableOrigins = new TreeMap<>();
        origins.forEach((pair, counts) -> immutableOrigins.put(pair, Map.copyOf(counts)));
        return new GraphView(id, channel, strength, nodes, edges,
                Map.copyOf(directed), Map.copyOf(immutableOrigins), false);
    }

    SymmetricGraph symmetrize(GraphView view) {
        int count = view.nodes().size();
        boolean binary = "BINARY_PAIR_PRESENCE".equals(view.strength());
        Map<String, Integer> indexes = new HashMap<>();
        for (int index = 0; index < count; index++) indexes.put(view.nodes().get(index), index);
        @SuppressWarnings("unchecked")
        Map<Integer, Double>[] rows = new Map[count];
        for (int index = 0; index < count; index++) rows[index] = new TreeMap<>();
        for (Map.Entry<DirectedPair, Double> entry : view.directedWeights().entrySet()) {
            int source = indexes.get(entry.getKey().source());
            int target = indexes.get(entry.getKey().target());
            if (source == target) continue;
            if (binary) {
                rows[source].put(target, 1.0);
                rows[target].put(source, 1.0);
            } else {
                rows[source].merge(target, entry.getValue(), Double::sum);
                rows[target].merge(source, entry.getValue(), Double::sum);
            }
        }
        int[][] targets = new int[count][];
        double[][] weights = new double[count][];
        for (int source = 0; source < count; source++) {
            targets[source] = new int[rows[source].size()];
            weights[source] = new double[rows[source].size()];
            int next = 0;
            for (Map.Entry<Integer, Double> entry : rows[source].entrySet()) {
                targets[source][next] = entry.getKey();
                weights[source][next] = entry.getValue();
                next++;
            }
        }
        List<List<String>> members = view.nodes().stream().map(List::of).toList();
        return new SymmetricGraph(view.nodes(), members, targets, weights);
    }

    ComponentResult weakComponents(GraphView view) {
        Map<String, List<PathStep>> adjacency = new TreeMap<>();
        view.nodes().forEach(node -> adjacency.put(node, new ArrayList<>()));
        for (EdgeEvidence edge : view.evidenceEdges()) {
            if (edge.selfEdge()) continue;
            adjacency.get(edge.source()).add(new PathStep(edge.target(), edge.edgeId()));
            adjacency.get(edge.target()).add(new PathStep(edge.source(), edge.edgeId()));
        }
        adjacency.values().forEach(steps -> steps.sort(Comparator.comparing(PathStep::node)
                .thenComparing(PathStep::edgeId)));
        Set<String> visited = new HashSet<>();
        List<List<String>> clusters = new ArrayList<>();
        Map<String, Object> paths = new TreeMap<>();
        for (String root : view.nodes()) {
            if (!visited.add(root)) continue;
            List<String> members = new ArrayList<>();
            Map<String, String> parent = new HashMap<>();
            Map<String, String> parentEdge = new HashMap<>();
            Deque<String> queue = new ArrayDeque<>();
            queue.add(root);
            while (!queue.isEmpty()) {
                String current = queue.removeFirst();
                members.add(current);
                for (PathStep step : adjacency.get(current)) {
                    if (visited.add(step.node())) {
                        parent.put(step.node(), current);
                        parentEdge.put(step.node(), step.edgeId());
                        queue.addLast(step.node());
                    }
                }
            }
            members.sort(String::compareTo);
            clusters.add(List.copyOf(members));
            for (String member : members) paths.put(member, path(root, member, parent, parentEdge));
        }
        return new ComponentResult(sortedClusters(clusters), Map.of(
                "evidence_path_semantics", "UNDIRECTED_BINARY_PATH_FROM_LEXICOGRAPHIC_COMPONENT_ROOT",
                "member_paths", paths));
    }

    ComponentResult strongComponents(GraphView view) {
        Map<String, List<PathStep>> forward = directedAdjacency(view, false);
        Map<String, List<PathStep>> reverse = directedAdjacency(view, true);
        List<String> finish = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        for (String node : view.nodes()) finishDepthFirst(node, forward, visited, finish);
        java.util.Collections.reverse(finish);
        visited.clear();
        List<List<String>> clusters = new ArrayList<>();
        for (String node : finish) {
            if (visited.contains(node)) continue;
            List<String> members = new ArrayList<>();
            collectDepthFirst(node, reverse, visited, members);
            members.sort(String::compareTo);
            clusters.add(List.copyOf(members));
        }
        clusters = sortedClusters(clusters);
        Map<String, Object> explanations = new TreeMap<>();
        List<Map<String, Object>> cycles = new ArrayList<>();
        for (List<String> cluster : clusters) {
            String root = cluster.getFirst();
            Map<String, Object> memberPaths = new TreeMap<>();
            for (String member : cluster) {
                memberPaths.put(member, Map.of(
                        "forward", shortestPath(root, member, forward, Set.copyOf(cluster)),
                        "reverse", shortestPath(member, root, forward, Set.copyOf(cluster))));
            }
            explanations.put(root, Map.of("members", cluster, "member_paths", memberPaths));
            List<String> participatingEdges = view.evidenceEdges().stream()
                    .filter(edge -> cluster.contains(edge.source()) && cluster.contains(edge.target()))
                    .filter(edge -> cluster.size() > 1 || edge.selfEdge())
                    .map(EdgeEvidence::edgeId).sorted().toList();
            if (!participatingEdges.isEmpty()) {
                cycles.add(Map.of("members", cluster, "participating_edge_ids", participatingEdges));
            }
        }
        return new ComponentResult(clusters, Map.of(
                "cycles", cycles,
                "evidence_path_semantics", "DIRECTED_FORWARD_AND_REVERSE_PATHS_WITHIN_SCC",
                "scc_explanations", explanations));
    }

    List<List<String>> stronglyConnectedNodeSets(GraphView view) {
        return strongComponents(view).clusters();
    }

    private Map<String, List<PathStep>> directedAdjacency(GraphView view, boolean reverse) {
        Map<String, List<PathStep>> result = new TreeMap<>();
        view.nodes().forEach(node -> result.put(node, new ArrayList<>()));
        for (EdgeEvidence edge : view.evidenceEdges()) {
            String source = reverse ? edge.target() : edge.source();
            String target = reverse ? edge.source() : edge.target();
            result.get(source).add(new PathStep(target, edge.edgeId()));
        }
        result.values().forEach(steps -> steps.sort(Comparator.comparing(PathStep::node)
                .thenComparing(PathStep::edgeId)));
        return result;
    }

    private void finishDepthFirst(
            String node, Map<String, List<PathStep>> adjacency, Set<String> visited, List<String> finish) {
        if (!visited.add(node)) return;
        for (PathStep step : adjacency.get(node)) finishDepthFirst(step.node(), adjacency, visited, finish);
        finish.add(node);
    }

    private void collectDepthFirst(
            String node, Map<String, List<PathStep>> adjacency, Set<String> visited, List<String> result) {
        if (!visited.add(node)) return;
        result.add(node);
        for (PathStep step : adjacency.get(node)) collectDepthFirst(step.node(), adjacency, visited, result);
    }

    private Object path(
            String root, String member, Map<String, String> parent, Map<String, String> parentEdge) {
        if (root.equals(member)) return Map.of("edge_ids", List.of(), "type_ids", List.of(root));
        List<String> nodes = new ArrayList<>();
        List<String> edges = new ArrayList<>();
        String current = member;
        nodes.add(current);
        while (!root.equals(current)) {
            edges.add(parentEdge.get(current));
            current = parent.get(current);
            nodes.add(current);
        }
        java.util.Collections.reverse(nodes);
        java.util.Collections.reverse(edges);
        return Map.of("edge_ids", edges, "type_ids", nodes);
    }

    private Object shortestPath(
            String start, String target, Map<String, List<PathStep>> adjacency, Set<String> allowed) {
        if (start.equals(target)) return Map.of("edge_ids", List.of(), "type_ids", List.of(start));
        Deque<String> queue = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        Map<String, String> parent = new HashMap<>();
        Map<String, String> parentEdge = new HashMap<>();
        visited.add(start);
        queue.add(start);
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            for (PathStep step : adjacency.get(current)) {
                if (!allowed.contains(step.node()) || !visited.add(step.node())) continue;
                parent.put(step.node(), current);
                parentEdge.put(step.node(), step.edgeId());
                if (step.node().equals(target)) return path(start, target, parent, parentEdge);
                queue.addLast(step.node());
            }
        }
        throw new IllegalStateException("Missing SCC evidence path from " + start + " to " + target);
    }

    private List<List<String>> sortedClusters(Collection<List<String>> input) {
        List<List<String>> result = input.stream().map(cluster -> cluster.stream().sorted().toList())
                .sorted(Comparator.comparing(cluster -> String.join("\u0000", cluster))).toList();
        return List.copyOf(result);
    }

    record ComponentResult(List<List<String>> clusters, Map<String, Object> evidence) {}
    private record PathStep(String node, String edgeId) {}
}
