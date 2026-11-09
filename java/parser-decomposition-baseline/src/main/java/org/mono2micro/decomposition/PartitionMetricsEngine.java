package org.mono2micro.decomposition;

import static org.mono2micro.decomposition.BaselineModel.DECLARED_CALL;
import static org.mono2micro.decomposition.BaselineModel.RECEIVER_DEPENDENCY;

import java.util.ArrayDeque;
import java.util.AbstractCollection;
import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.AbstractSet;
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
import java.util.NoSuchElementException;
import java.util.SortedMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.mono2micro.decomposition.BaselineModel.BaselineInput;
import org.mono2micro.decomposition.BaselineModel.DirectedPair;
import org.mono2micro.decomposition.BaselineModel.EdgeEvidence;
import org.mono2micro.decomposition.BaselineModel.ExternalCall;
import org.mono2micro.decomposition.BaselineModel.GraphView;
import org.mono2micro.decomposition.BaselineModel.NodeInfo;
import org.mono2micro.decomposition.BaselineModel.Partition;

final class PartitionMetricsEngine {
    private static final List<String> CHANNELS = List.of(DECLARED_CALL, RECEIVER_DEPENDENCY, "ALL");

    /**
     * Values that depend only on a graph view, only on one partition, or only on a pair of
     * partitions were previously recomputed for every partition, every cluster and every
     * comparison. Each cache below holds a pure function of its key, so a cached value is the
     * value the repeated computation produced.
     */
    private final Map<String, Map<String, Double>> centralityByView = new HashMap<>();
    private final Map<String, Map<String, Object>> nodeCentralityByView = new HashMap<>();
    private final Map<String, ViewIncidence> incidenceByView = new HashMap<>();
    private final Map<String, Map<String, List<String>>> clusterMembersByPartition = new HashMap<>();
    private final Map<String, Map<String, Integer>> clusterOrdinalByPartition = new HashMap<>();
    private final Map<String, Long> coMembershipPairCounts = new HashMap<>();

    AnalysisResult analyze(
            BaselineInput input, Map<String, GraphView> views, List<Partition> partitions) {
        List<Map<String, Object>> partitionMetrics = new ArrayList<>();
        Map<String, NodeInfo> nodes = new HashMap<>();
        input.nodes().forEach(node -> nodes.put(node.id(), node));
        Map<String, List<ExternalCall>> externalByType = new HashMap<>();
        input.externalCalls().forEach(call -> externalByType
                .computeIfAbsent(call.callerTypeId(), ignored -> new ArrayList<>()).add(call));
        for (Partition partition : partitions) {
            GraphView view = views.get(partition.assignment().graphView());
            Map<String, Double> betweenness = centralityByView.computeIfAbsent(view.id(), ignored -> betweenness(view));
            partitionMetrics.add(analyzePartition(input, view, partition, betweenness));
        }
        Map<String, Object> comparison = comparisons(partitions, views);
        @SuppressWarnings("unchecked")
        Map<String, Object> stability = (Map<String, Object>) comparison.get("partition_stability_summaries");
        List<Map<String, Object>> completedMetrics = partitionMetrics.stream().map(metric -> {
            Map<String, Object> completed = new TreeMap<>(metric);
            completed.put("stability", stability.get(metric.get("partition_id").toString()));
            return Map.copyOf(completed);
        }).toList();
        SortedMap<String, Map<String, Object>> clusterMetrics = new LazyClusterMetrics(
                input, views, partitions, nodes, externalByType);
        return new AnalysisResult(List.copyOf(completedMetrics), clusterMetrics, comparison);
    }

    private Map<String, Object> analyzePartition(
            BaselineInput input, GraphView view, Partition partition, Map<String, Double> betweenness) {
        List<Map<String, Object>> coupling = couplingMatrix(view.evidenceEdges(), partition.membership());

        Map<String, Object> metric = new TreeMap<>();
        metric.put("algorithm_assignment", partition.assignment());
        metric.put("boundary_cut", boundaryCut(view.evidenceEdges(), partition.membership()));
        metric.put("cluster_count", partition.clusters().size());
        metric.put("cluster_sizes", partition.clusters().stream().map(List::size).sorted().toList());
        metric.put("coupling_matrix", coupling);
        metric.put("cycle_diagnostics", quotientCycles(view.evidenceEdges(), partition.membership()));
        metric.put("internal_edge_ratio", internalEdgeRatio(view.evidenceEdges(), partition.membership()));
        metric.put("node_centrality", nodeCentralityByView.computeIfAbsent(
                view.id(), ignored -> nodeCentrality(view, betweenness)));
        metric.put("node_universe_coverage", ratioMetric(partition.membership().size(), input.nodes().size(),
                "DEFINED", "UNDEFINED_EMPTY_NODE_UNIVERSE"));
        metric.put("partition_id", partition.id());
        metric.put("self_edge_count", view.evidenceEdges().stream().filter(EdgeEvidence::selfEdge).count());
        metric.put("singleton_count", partition.clusters().stream().filter(cluster -> cluster.size() == 1).count());
        metric.put("traceability", Map.of(
                "cluster_membership_explanation_coverage", 1.0,
                "input_edge_evidence_closure", 1.0,
                "source_drill_down_coverage", 1.0));
        return Map.copyOf(metric);
    }

    /**
     * Sorted second-pass reconstruction of cluster metrics. Only the metric currently requested by
     * JSON serialization or cluster-evidence publication exists as an object graph; the complete
     * cluster-metric universe is never retained in heap.
     */
    private final class LazyClusterMetrics extends AbstractMap<String, Map<String, Object>>
            implements SortedMap<String, Map<String, Object>> {
        private final BaselineInput input;
        private final Map<String, GraphView> views;
        private final Map<String, NodeInfo> nodes;
        private final Map<String, List<ExternalCall>> externalByType;
        private final SortedMap<String, ClusterDefinition> definitions = new TreeMap<>();

        LazyClusterMetrics(
                BaselineInput input,
                Map<String, GraphView> views,
                List<Partition> partitions,
                Map<String, NodeInfo> nodes,
                Map<String, List<ExternalCall>> externalByType) {
            this.input = input;
            this.views = views;
            this.nodes = nodes;
            this.externalByType = externalByType;
            for (Partition partition : partitions) {
                for (List<String> members : partition.clusters()) {
                    String id = PartitionGenerator.clusterId(partition.id(), members);
                    if (definitions.put(id, new ClusterDefinition(partition, members)) != null) {
                        throw new IllegalStateException("Duplicate cluster metric identifier: " + id);
                    }
                }
            }
        }

        @Override public Comparator<? super String> comparator() { return null; }
        @Override public String firstKey() { return definitions.firstKey(); }
        @Override public String lastKey() { return definitions.lastKey(); }
        @Override public SortedMap<String, Map<String, Object>> headMap(String toKey) {
            throw new UnsupportedOperationException("Read-only streaming metric map");
        }
        @Override public SortedMap<String, Map<String, Object>> subMap(String fromKey, String toKey) {
            throw new UnsupportedOperationException("Read-only streaming metric map");
        }
        @Override public SortedMap<String, Map<String, Object>> tailMap(String fromKey) {
            throw new UnsupportedOperationException("Read-only streaming metric map");
        }
        @Override public int size() { return definitions.size(); }

        @Override public Map<String, Object> get(Object key) {
            ClusterDefinition definition = definitions.get(key);
            return definition == null ? null : metric(key.toString(), definition);
        }

        @Override public Set<Entry<String, Map<String, Object>>> entrySet() {
            return new AbstractSet<>() {
                @Override public int size() { return definitions.size(); }
                @Override public java.util.Iterator<Entry<String, Map<String, Object>>> iterator() {
                    java.util.Iterator<Entry<String, ClusterDefinition>> source = definitions.entrySet().iterator();
                    return new java.util.Iterator<>() {
                        @Override public boolean hasNext() { return source.hasNext(); }
                        @Override public Entry<String, Map<String, Object>> next() {
                            Entry<String, ClusterDefinition> entry = source.next();
                            return new SimpleImmutableEntry<>(entry.getKey(), metric(entry.getKey(), entry.getValue()));
                        }
                    };
                }
            };
        }

        private Map<String, Object> metric(String id, ClusterDefinition definition) {
            Partition partition = definition.partition();
            GraphView view = views.get(partition.assignment().graphView());
            Map<String, Double> betweenness = centralityByView.computeIfAbsent(
                    view.id(), ignored -> betweenness(view));
            return clusterMetric(input, view, partition, id, definition.members(), nodes,
                    externalByType, betweenness);
        }
    }

    private record ClusterDefinition(Partition partition, List<String> members) {}

    private Map<String, Object> clusterMetric(
            BaselineInput input,
            GraphView view,
            Partition partition,
            String clusterId,
            List<String> members,
            Map<String, NodeInfo> nodes,
            Map<String, List<ExternalCall>> externalByType,
            Map<String, Double> betweenness) {
        Set<String> memberSet = Set.copyOf(members);
        // Every internal, incoming or outgoing edge touches a member, so only incident edges are
        // examined. Incident edges are returned in the view's own edge order, so each of the three
        // lists keeps exactly the order the previous full scans produced.
        List<EdgeEvidence> internal = new ArrayList<>();
        List<EdgeEvidence> incoming = new ArrayList<>();
        List<EdgeEvidence> outgoing = new ArrayList<>();
        for (EdgeEvidence edge : incidence(view).incident(members)) {
            boolean sourceMember = memberSet.contains(edge.source());
            boolean targetMember = memberSet.contains(edge.target());
            if (sourceMember && targetMember) internal.add(edge);
            else if (targetMember) incoming.add(edge);
            else if (sourceMember) outgoing.add(edge);
        }
        Map<String, Object> result = new TreeMap<>();
        result.put("boundary", Map.of(
                "incoming", directionalCounts(incoming),
                "outgoing", directionalCounts(outgoing)));
        result.put("centrality_diagnostics", centralityDiagnostics(
                members, internal, incoming, outgoing, betweenness));
        result.put("cluster_id", clusterId);
        result.put("cohesion", cohesion(members.size(), internal, incoming, outgoing));
        result.put("contributing_edge_ids", Map.of(
                "incoming", incoming.stream().map(EdgeEvidence::edgeId).sorted().toList(),
                "internal", internal.stream().map(EdgeEvidence::edgeId).sorted().toList(),
                "outgoing", outgoing.stream().map(EdgeEvidence::edgeId).sorted().toList()));
        result.put("cycle_diagnostics", inducedCycles(view.nodes(), internal));
        result.put("external_exposure", externalExposure(members, externalByType));
        result.put("fan_in", directionalCounts(incoming));
        result.put("fan_out", directionalCounts(outgoing));
        result.put("instability", instability(incoming, outgoing));
        result.put("member_count", members.size());
        result.put("member_stable_type_ids", members);
        result.put("member_qualified_names", members.stream().map(id -> nodes.get(id).qualifiedName()).toList());
        result.put("partition_id", partition.id());
        result.put("self_edges", internal.stream().filter(EdgeEvidence::selfEdge)
                .map(EdgeEvidence::edgeId).sorted().toList());
        result.put("traceability", Map.of(
                "algorithm_assignment_present", true,
                "edge_evidence_closure", 1.0,
                "member_source_evidence_coverage", ratioMetric(
                        members.stream().filter(id -> nodes.get(id).sourceEvidence() != null).count(),
                        members.size(), "DEFINED", "UNDEFINED_EMPTY_CLUSTER")));
        return Map.copyOf(result);
    }

    private Map<String, Object> cohesion(
            int memberCount,
            List<EdgeEvidence> internal,
            List<EdgeEvidence> incoming,
            List<EdgeEvidence> outgoing) {
        Map<String, Object> result = new TreeMap<>();
        for (String channel : CHANNELS) {
            long internalCount = nonSelfCount(internal, channel);
            long boundaryCount = channelCount(incoming, channel) + channelCount(outgoing, channel);
            Set<DirectedPair> internalPairs = pairs(internal, channel, true);
            Map<String, Object> values = new TreeMap<>();
            values.put("binary_density", memberCount <= 1
                    ? undefinedMetric("UNDEFINED_SINGLETON")
                    : ratioMetric(internalPairs.size(), (long) memberCount * (memberCount - 1),
                            "DEFINED", "UNDEFINED_SINGLETON"));
            values.put("internal_occurrence_share", ratioMetric(internalCount,
                    internalCount + boundaryCount, "DEFINED", "UNDEFINED_NO_INCIDENT_EVIDENCE"));
            values.put("internal_occurrences", internalCount);
            values.put("boundary_occurrences", boundaryCount);
            result.put(channel, values);
        }
        return Map.copyOf(result);
    }

    private Map<String, Object> boundaryCut(List<EdgeEvidence> edges, Map<String, String> membership) {
        Map<String, Object> result = new TreeMap<>();
        for (String channel : CHANNELS) {
            List<EdgeEvidence> accepted = edges.stream().filter(edge -> channelMatches(edge, channel))
                    .filter(edge -> !edge.selfEdge()).toList();
            long cut = accepted.stream().filter(edge -> !membership.get(edge.source()).equals(membership.get(edge.target())))
                    .count();
            Set<DirectedPair> allPairs = pairs(accepted, "ALL", false);
            Set<DirectedPair> cutPairs = new TreeSet<>();
            accepted.stream().filter(edge -> !membership.get(edge.source()).equals(membership.get(edge.target())))
                    .forEach(edge -> cutPairs.add(new DirectedPair(edge.source(), edge.target())));
            result.put(channel, Map.of(
                    "cut_edge_ids", accepted.stream()
                            .filter(edge -> !membership.get(edge.source()).equals(membership.get(edge.target())))
                            .map(EdgeEvidence::edgeId).sorted().toList(),
                    "distinct_pair_cut_ratio", ratioMetric(cutPairs.size(), allPairs.size(),
                            "DEFINED", "UNDEFINED_NO_NON_SELF_PAIRS"),
                    "occurrence_cut_ratio", ratioMetric(cut, accepted.size(),
                            "DEFINED", "UNDEFINED_NO_NON_SELF_OCCURRENCES")));
        }
        return Map.copyOf(result);
    }

    private Map<String, Object> internalEdgeRatio(List<EdgeEvidence> edges, Map<String, String> membership) {
        Map<String, Object> result = new TreeMap<>();
        for (String channel : CHANNELS) {
            List<EdgeEvidence> accepted = edges.stream().filter(edge -> channelMatches(edge, channel))
                    .filter(edge -> !edge.selfEdge()).toList();
            long internal = accepted.stream().filter(edge -> membership.get(edge.source())
                    .equals(membership.get(edge.target()))).count();
            result.put(channel, ratioMetric(internal, accepted.size(),
                    "DEFINED", "UNDEFINED_NO_NON_SELF_OCCURRENCES"));
        }
        return Map.copyOf(result);
    }

    private List<Map<String, Object>> couplingMatrix(
            List<EdgeEvidence> edges, Map<String, String> membership) {
        Map<String, List<EdgeEvidence>> grouped = new TreeMap<>();
        for (EdgeEvidence edge : edges) {
            if (edge.selfEdge()) continue;
            String source = membership.get(edge.source());
            String target = membership.get(edge.target());
            if (source.equals(target)) continue;
            grouped.computeIfAbsent(source + "\u0000" + target, ignored -> new ArrayList<>()).add(edge);
        }
        List<Map<String, Object>> result = new ArrayList<>();
        grouped.forEach((key, values) -> {
            String[] clusters = key.split("\u0000", 2);
            Map<String, Object> row = new TreeMap<>();
            row.put("distinct_directed_type_pair_counts", Map.of(
                    DECLARED_CALL, pairs(values, DECLARED_CALL, false).size(),
                    RECEIVER_DEPENDENCY, pairs(values, RECEIVER_DEPENDENCY, false).size(),
                    "ALL", pairs(values, "ALL", false).size()));
            row.put("edge_ids", values.stream().map(EdgeEvidence::edgeId).sorted().toList());
            row.put("occurrence_counts", originCounts(values));
            row.put("source_cluster_id", clusters[0]);
            row.put("target_cluster_id", clusters[1]);
            result.add(Map.copyOf(row));
        });
        return List.copyOf(result);
    }

    private Map<String, Object> directionalCounts(List<EdgeEvidence> edges) {
        Map<String, Object> result = new TreeMap<>();
        for (String channel : CHANNELS) {
            result.put(channel, Map.of(
                    "distinct_directed_type_pairs", pairs(edges, channel, false).size(),
                    "occurrences", channelCount(edges, channel)));
        }
        return Map.copyOf(result);
    }

    private Map<String, Object> instability(List<EdgeEvidence> incoming, List<EdgeEvidence> outgoing) {
        long inbound = pairs(incoming, "ALL", false).size();
        long outbound = pairs(outgoing, "ALL", false).size();
        Map<String, Object> result = new TreeMap<>();
        result.put("distinct_inbound_pairs", inbound);
        result.put("distinct_outbound_pairs", outbound);
        result.put("occurrences_by_origin", Map.of(
                "incoming", originCounts(incoming), "outgoing", originCounts(outgoing)));
        result.put("value", inbound + outbound == 0 ? null : (double) outbound / (inbound + outbound));
        result.put("status", inbound + outbound == 0 ? "UNDEFINED_ISOLATE" : "DEFINED");
        return result;
    }

    private Map<String, Object> centralityDiagnostics(
            List<String> members,
            List<EdgeEvidence> internal,
            List<EdgeEvidence> incoming,
            List<EdgeEvidence> outgoing,
            Map<String, Double> betweenness) {
        List<EdgeEvidence> incident = new ArrayList<>();
        incident.addAll(internal.stream().filter(edge -> !edge.selfEdge()).toList());
        incident.addAll(incoming);
        incident.addAll(outgoing);
        Map<String, Long> volume = new TreeMap<>();
        members.forEach(member -> volume.put(member, 0L));
        for (EdgeEvidence edge : incident) {
            if (volume.containsKey(edge.source())) volume.merge(edge.source(), 1L, Long::sum);
            if (volume.containsKey(edge.target())) volume.merge(edge.target(), 1L, Long::sum);
        }
        long total = volume.values().stream().mapToLong(Long::longValue).sum();
        long highest = volume.values().stream().mapToLong(Long::longValue).max().orElse(0);
        List<String> highestTypes = volume.entrySet().stream().filter(entry -> entry.getValue() == highest)
                .map(Map.Entry::getKey).toList();
        return Map.of(
                "betweenness_by_member", members.stream().collect(TreeMap::new,
                        (map, member) -> map.put(member, betweenness.getOrDefault(member, 0.0)), TreeMap::putAll),
                "highest_incident_evidence_member_ids", highestTypes,
                "highest_incident_evidence_share", ratioMetric(highest, total,
                        "DEFINED", "UNDEFINED_NO_INCIDENT_EVIDENCE"),
                "incident_occurrences_by_member", volume);
    }

    private Map<String, Object> externalExposure(
            List<String> members, Map<String, List<ExternalCall>> externalByType) {
        List<ExternalCall> calls = members.stream().flatMap(member -> externalByType
                .getOrDefault(member, List.of()).stream()).toList();
        return Map.of(
                "declared_external_call_occurrences", calls.size(),
                "distinct_external_declaring_types", calls.stream().map(ExternalCall::declaringType)
                        .filter(value -> !value.isBlank()).distinct().sorted().toList(),
                "method_edge_ids", calls.stream().map(ExternalCall::edgeId).sorted().toList());
    }

    private Map<String, Object> nodeCentrality(GraphView view, Map<String, Double> betweenness) {
        Map<String, Object> result = new TreeMap<>();
        for (String node : view.nodes()) {
            List<EdgeEvidence> incoming = view.evidenceEdges().stream()
                    .filter(edge -> !edge.selfEdge() && edge.target().equals(node)).toList();
            List<EdgeEvidence> outgoing = view.evidenceEdges().stream()
                    .filter(edge -> !edge.selfEdge() && edge.source().equals(node)).toList();
            result.put(node, Map.of(
                    "betweenness_directed_binary", betweenness.getOrDefault(node, 0.0),
                    "fan_in", directionalCounts(incoming),
                    "fan_out", directionalCounts(outgoing)));
        }
        return Map.copyOf(result);
    }

    /**
     * Brandes betweenness over node indexes rather than node labels. Node indexes follow the
     * view's own ascending node order and every adjacency list is ascending, so the breadth-first
     * order, the predecessor order, the stack order and therefore every floating point
     * accumulation are the ones the label-keyed maps produced.
     */
    private Map<String, Double> betweenness(GraphView view) {
        List<String> labels = view.nodes();
        int count = labels.size();
        Map<String, Integer> indexes = new HashMap<>();
        for (int index = 0; index < count; index++) indexes.put(labels.get(index), index);
        List<TreeSet<Integer>> ordered = new ArrayList<>(count);
        for (int index = 0; index < count; index++) ordered.add(new TreeSet<>());
        for (DirectedPair pair : view.directedWeights().keySet()) {
            if (pair.source().equals(pair.target())) continue;
            ordered.get(indexes.get(pair.source())).add(indexes.get(pair.target()));
        }
        int[][] adjacency = new int[count][];
        for (int index = 0; index < count; index++) {
            int[] targets = new int[ordered.get(index).size()];
            int next = 0;
            for (int target : ordered.get(index)) targets[next++] = target;
            adjacency[index] = targets;
        }
        double[] centrality = new double[count];
        int[] stack = new int[count];
        int[] queue = new int[count];
        int[] distance = new int[count];
        double[] paths = new double[count];
        double[] dependency = new double[count];
        int[][] predecessors = new int[count][];
        int[] predecessorCount = new int[count];
        for (int index = 0; index < count; index++) predecessors[index] = new int[4];
        for (int source = 0; source < count; source++) {
            Arrays.fill(distance, -1);
            Arrays.fill(paths, 0.0);
            Arrays.fill(dependency, 0.0);
            Arrays.fill(predecessorCount, 0);
            distance[source] = 0;
            paths[source] = 1.0;
            int head = 0;
            int tail = 0;
            int top = 0;
            queue[tail++] = source;
            while (head < tail) {
                int current = queue[head++];
                stack[top++] = current;
                for (int target : adjacency[current]) {
                    if (distance[target] < 0) {
                        distance[target] = distance[current] + 1;
                        queue[tail++] = target;
                    }
                    if (distance[target] == distance[current] + 1) {
                        paths[target] = paths[target] + paths[current];
                        if (predecessorCount[target] == predecessors[target].length) {
                            predecessors[target] = Arrays.copyOf(predecessors[target],
                                    predecessors[target].length * 2);
                        }
                        predecessors[target][predecessorCount[target]++] = current;
                    }
                }
            }
            while (top > 0) {
                int target = stack[--top];
                for (int index = 0; index < predecessorCount[target]; index++) {
                    int predecessor = predecessors[target][index];
                    double contribution = paths[predecessor] / paths[target] * (1.0 + dependency[target]);
                    dependency[predecessor] = dependency[predecessor] + contribution;
                }
                if (target != source) centrality[target] = centrality[target] + dependency[target];
            }
        }
        Map<String, Double> result = new TreeMap<>();
        for (int index = 0; index < count; index++) result.put(labels.get(index), centrality[index]);
        return Map.copyOf(result);
    }

    private ViewIncidence incidence(GraphView view) {
        return incidenceByView.computeIfAbsent(view.id(), ignored -> new ViewIncidence(view));
    }

    /** Positions of the edges incident to each node, in the view's own ascending edge order. */
    private static final class ViewIncidence {
        private final List<EdgeEvidence> edges;
        private final Map<String, int[]> positionsByNode = new HashMap<>();

        ViewIncidence(GraphView view) {
            this.edges = view.evidenceEdges();
            Map<String, List<Integer>> incident = new HashMap<>();
            for (int position = 0; position < edges.size(); position++) {
                EdgeEvidence edge = edges.get(position);
                incident.computeIfAbsent(edge.source(), ignored -> new ArrayList<>()).add(position);
                if (!edge.source().equals(edge.target())) {
                    incident.computeIfAbsent(edge.target(), ignored -> new ArrayList<>()).add(position);
                }
            }
            incident.forEach((node, positions) -> {
                int[] values = new int[positions.size()];
                for (int index = 0; index < values.length; index++) values[index] = positions.get(index);
                positionsByNode.put(node, values);
            });
        }

        List<EdgeEvidence> incident(List<String> members) {
            int total = 0;
            for (String member : members) {
                int[] positions = positionsByNode.get(member);
                if (positions != null) total += positions.length;
            }
            int[] merged = new int[total];
            int next = 0;
            for (String member : members) {
                int[] positions = positionsByNode.get(member);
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
    }

    private Map<String, Object> inducedCycles(List<String> allNodes, List<EdgeEvidence> internal) {
        Set<String> nodes = new TreeSet<>();
        internal.forEach(edge -> { nodes.add(edge.source()); nodes.add(edge.target()); });
        List<List<String>> components = stronglyConnected(nodes, internal.stream()
                .filter(edge -> !edge.selfEdge()).map(edge -> new DirectedPair(edge.source(), edge.target())).toList());
        List<Map<String, Object>> cycles = new ArrayList<>();
        for (List<String> component : components) {
            Set<String> componentNodes = Set.copyOf(component);
            List<String> edges = internal.stream()
                    .filter(edge -> componentNodes.contains(edge.source())
                            && componentNodes.contains(edge.target()))
                    .filter(edge -> component.size() > 1 || edge.selfEdge())
                    .map(EdgeEvidence::edgeId).sorted().toList();
            if (!edges.isEmpty()) cycles.add(Map.of("member_type_ids", component, "participating_edge_ids", edges));
        }
        return Map.of("cycle_count", cycles.size(), "cycles", cycles);
    }

    private Map<String, Object> quotientCycles(List<EdgeEvidence> edges, Map<String, String> membership) {
        List<DirectedPair> pairs = edges.stream().filter(edge -> !edge.selfEdge())
                .map(edge -> new DirectedPair(membership.get(edge.source()), membership.get(edge.target())))
                .filter(pair -> !pair.source().equals(pair.target())).distinct().sorted().toList();
        Set<String> clusters = new TreeSet<>(membership.values());
        List<List<String>> components = stronglyConnected(clusters, pairs);
        List<Map<String, Object>> cycles = new ArrayList<>();
        for (List<String> component : components.stream().filter(component -> component.size() > 1).toList()) {
            Set<String> componentClusters = Set.copyOf(component);
            List<EdgeEvidence> participating = edges.stream()
                    .filter(edge -> componentClusters.contains(membership.get(edge.source()))
                            && componentClusters.contains(membership.get(edge.target())))
                    .filter(edge -> !membership.get(edge.source()).equals(membership.get(edge.target()))).toList();
            cycles.add(Map.of(
                    "cluster_ids", component,
                    "edge_ids", participating.stream().map(EdgeEvidence::edgeId).sorted().toList(),
                    "origins", originCounts(participating),
                    "type_edges", participating.stream().map(edge -> Map.of(
                            "source_type_id", edge.source(), "target_type_id", edge.target())).distinct().toList()));
        }
        return Map.of("cyclic_quotient_scc_count", cycles.size(), "cyclic_quotient_sccs", cycles);
    }

    private List<List<String>> stronglyConnected(Set<String> nodes, List<DirectedPair> pairs) {
        Map<String, List<String>> forward = new TreeMap<>();
        Map<String, List<String>> reverse = new TreeMap<>();
        nodes.forEach(node -> { forward.put(node, new ArrayList<>()); reverse.put(node, new ArrayList<>()); });
        for (DirectedPair pair : pairs) {
            forward.computeIfAbsent(pair.source(), ignored -> new ArrayList<>()).add(pair.target());
            reverse.computeIfAbsent(pair.target(), ignored -> new ArrayList<>()).add(pair.source());
        }
        forward.values().forEach(list -> list.sort(String::compareTo));
        reverse.values().forEach(list -> list.sort(String::compareTo));
        List<String> finish = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        for (String node : nodes) finish(node, forward, visited, finish);
        java.util.Collections.reverse(finish);
        visited.clear();
        List<List<String>> result = new ArrayList<>();
        for (String node : finish) {
            if (visited.contains(node)) continue;
            List<String> component = new ArrayList<>();
            collect(node, reverse, visited, component);
            component.sort(String::compareTo);
            result.add(List.copyOf(component));
        }
        result.sort(Comparator.comparing(component -> String.join("\u0000", component)));
        return List.copyOf(result);
    }

    private void finish(String node, Map<String, List<String>> graph, Set<String> visited, List<String> finish) {
        if (!visited.add(node)) return;
        for (String target : graph.getOrDefault(node, List.of())) finish(target, graph, visited, finish);
        finish.add(node);
    }

    private void collect(String node, Map<String, List<String>> graph, Set<String> visited, List<String> result) {
        if (!visited.add(node)) return;
        result.add(node);
        for (String target : graph.getOrDefault(node, List.of())) collect(target, graph, visited, result);
    }

    private Map<String, Long> originCounts(List<EdgeEvidence> edges) {
        Map<String, Long> result = new TreeMap<>();
        result.put(DECLARED_CALL, 0L);
        result.put(RECEIVER_DEPENDENCY, 0L);
        edges.forEach(edge -> result.merge(edge.origin(), 1L, Long::sum));
        result.put("ALL", (long) edges.size());
        return Map.copyOf(result);
    }

    private long channelCount(List<EdgeEvidence> edges, String channel) {
        return edges.stream().filter(edge -> channelMatches(edge, channel)).count();
    }

    private long nonSelfCount(List<EdgeEvidence> edges, String channel) {
        return edges.stream().filter(edge -> !edge.selfEdge() && channelMatches(edge, channel)).count();
    }

    private boolean channelMatches(EdgeEvidence edge, String channel) {
        return "ALL".equals(channel) || channel.equals(edge.origin());
    }

    private Set<DirectedPair> pairs(List<EdgeEvidence> edges, String channel, boolean excludeSelf) {
        Set<DirectedPair> result = new TreeSet<>();
        edges.stream().filter(edge -> channelMatches(edge, channel))
                .filter(edge -> !excludeSelf || !edge.selfEdge())
                .forEach(edge -> result.add(new DirectedPair(edge.source(), edge.target())));
        return result;
    }

    private Map<String, Object> ratioMetric(long numerator, long denominator, String defined, String undefined) {
        Map<String, Object> result = new TreeMap<>();
        result.put("denominator", denominator);
        result.put("numerator", numerator);
        result.put("status", denominator == 0 ? undefined : defined);
        result.put("value", denominator == 0 ? null : (double) numerator / denominator);
        return result;
    }

    private Map<String, Object> undefinedMetric(String status) {
        Map<String, Object> result = new TreeMap<>();
        result.put("denominator", 0);
        result.put("numerator", 0);
        result.put("status", status);
        result.put("value", null);
        return result;
    }

    Map<String, Object> comparisons(
            List<Partition> partitions, Map<String, GraphView> views) {
        Map<String, List<Double>> byPartition = new TreeMap<>();
        partitions.forEach(partition -> byPartition.put(partition.id(), new ArrayList<>()));
        for (int first = 0; first < partitions.size(); first++) {
            for (int second = first + 1; second < partitions.size(); second++) {
                Partition left = partitions.get(first);
                Partition right = partitions.get(second);
                PairJaccard metric = coMembershipJaccard(left, right);
                byPartition.get(left.id()).add(metric.value());
                byPartition.get(right.id()).add(metric.value());
            }
        }
        Map<String, Object> summaries = new TreeMap<>();
        byPartition.forEach((id, values) -> summaries.put(id, Map.of(
                "comparison_count", values.size(),
                "maximum", values.stream().mapToDouble(Double::doubleValue).max().orElse(1.0),
                "mean", values.stream().mapToDouble(Double::doubleValue).average().orElse(1.0),
                "minimum", values.stream().mapToDouble(Double::doubleValue).min().orElse(1.0))));
        List<Map<String, Object>> comparisons = new PairComparisonList(partitions);
        List<Map<String, Object>> seedComparisons = new SeedComparisonList(partitions, views);
        Map<String, Object> result = new TreeMap<>();
        result.put("comparison_count", comparisons.size());
        result.put("comparisons", comparisons);
        result.put("metric", "PAIRWISE_CO_MEMBERSHIP_JACCARD");
        result.put("partition_stability_summaries", summaries);
        result.put("stochastic_seed_comparison_count", seedComparisons.size());
        result.put("stochastic_seed_comparisons", seedComparisons);
        return Map.copyOf(result);
    }

    private final class PairComparisonList extends AbstractList<Map<String, Object>> {
        private final List<Partition> partitions;
        private final int size;

        PairComparisonList(List<Partition> partitions) {
            this.partitions = partitions;
            this.size = Math.multiplyExact(partitions.size(), partitions.size() - 1) / 2;
        }

        @Override public int size() { return size; }

        @Override public Map<String, Object> get(int requested) {
            if (requested < 0 || requested >= size) throw new IndexOutOfBoundsException(requested);
            int index = requested;
            for (int first = 0; first < partitions.size(); first++) {
                int rowSize = partitions.size() - first - 1;
                if (index >= rowSize) { index -= rowSize; continue; }
                Partition left = partitions.get(first);
                Partition right = partitions.get(first + index + 1);
                PairJaccard metric = coMembershipJaccard(left, right);
                Map<String, Object> row = new TreeMap<>();
                row.put("degenerate_empty_union", metric.degenerate());
                row.put("first_algorithm", left.assignment().algorithm());
                row.put("first_graph_view", left.assignment().graphView());
                row.put("first_partition_id", left.id());
                row.put("pairwise_co_membership_jaccard", metric.value());
                row.put("second_algorithm", right.assignment().algorithm());
                row.put("second_graph_view", right.assignment().graphView());
                row.put("second_partition_id", right.id());
                return Map.copyOf(row);
            }
            throw new IndexOutOfBoundsException(requested);
        }
    }

    private final class SeedComparisonList extends AbstractList<Map<String, Object>> {
        private final List<SeedPair> pairs;
        private final Map<String, GraphView> views;

        SeedComparisonList(List<Partition> partitions, Map<String, GraphView> views) {
            this.views = views;
        List<Partition> community = partitions.stream()
                .filter(partition -> Set.of("LOUVAIN", "LEIDEN")
                        .contains(partition.assignment().algorithm()))
                .sorted(Comparator.comparing((Partition partition) -> partition.assignment().algorithm())
                        .thenComparing(partition -> partition.assignment().graphView())
                        .thenComparing(partition -> partition.assignment().resolution())
                        .thenComparing(partition -> partition.assignment().seed()))
                .toList();
            List<SeedPair> accepted = new ArrayList<>();
        for (int first = 0; first < community.size(); first++) {
            Partition left = community.get(first);
            for (int second = first + 1; second < community.size(); second++) {
                Partition right = community.get(second);
                if (!sameSeedComparisonGroup(left, right)) continue;
                    accepted.add(new SeedPair(left, right));
            }
        }
            this.pairs = List.copyOf(accepted);
        }

        @Override public int size() { return pairs.size(); }

        @Override public Map<String, Object> get(int index) {
            SeedPair pair = pairs.get(index);
            Partition left = pair.left();
            Partition right = pair.right();
            List<String> changedMembers = changedMembers(left, right);
            Collection<Map<String, Object>> changes = new MembershipChangeCollection(
                    left, right, changedMembers);
            Set<String> changedSet = Set.copyOf(changedMembers);
            GraphView view = views.get(left.assignment().graphView());
            Collection<Map<String, Object>> responsibleEdges = new ResponsibleEdgeCollection(view, changedSet);
            PairJaccard jaccard = coMembershipJaccard(left, right);
            Map<String, Object> row = new TreeMap<>();
            row.put("algorithm", left.assignment().algorithm());
            row.put("first_partition_id", left.id());
            row.put("first_seed", left.assignment().seed());
            row.put("graph_view", left.assignment().graphView());
            row.put("membership_change_count", changes.size());
            row.put("membership_changes", changes);
            row.put("pairwise_co_membership_jaccard", jaccard.value());
            row.put("partition_membership_identical", changes.isEmpty());
            row.put("resolution", left.assignment().resolution());
            row.put("responsible_evidence_edges", responsibleEdges);
            row.put("responsible_evidence_semantics",
                    "NON_SELF_VIEW_EDGES_INCIDENT_TO_CHANGED_MEMBERS; ASSOCIATED_EVIDENCE_NOT_CAUSAL_ATTRIBUTION");
            row.put("second_partition_id", right.id());
            row.put("second_seed", right.assignment().seed());
            return Map.copyOf(row);
        }
    }

    private boolean sameSeedComparisonGroup(Partition left, Partition right) {
        return left.assignment().algorithm().equals(right.assignment().algorithm())
                && left.assignment().graphView().equals(right.assignment().graphView())
                && left.assignment().resolution().equals(right.assignment().resolution())
                && !left.assignment().seed().equals(right.assignment().seed());
    }

    private List<String> changedMembers(Partition left, Partition right) {
        List<String> result = new ArrayList<>();
        for (String member : new TreeSet<>(left.membership().keySet())) {
            List<String> firstMembers = clusterMembers(left, member);
            List<String> secondMembers = clusterMembers(right, member);
            if (firstMembers.equals(secondMembers)) continue;
            result.add(member);
        }
        return List.copyOf(result);
    }

    private final class MembershipChangeCollection extends AbstractCollection<Map<String, Object>> {
        private final Partition left;
        private final Partition right;
        private final List<String> members;

        MembershipChangeCollection(Partition left, Partition right, List<String> members) {
            this.left = left;
            this.right = right;
            this.members = members;
        }

        @Override public int size() { return members.size(); }
        @Override public java.util.Iterator<Map<String, Object>> iterator() {
            java.util.Iterator<String> source = members.iterator();
            return new java.util.Iterator<>() {
                @Override public boolean hasNext() { return source.hasNext(); }
                @Override public Map<String, Object> next() {
                    String member = source.next();
                    List<String> firstMembers = clusterMembers(left, member);
                    List<String> secondMembers = clusterMembers(right, member);
                    Set<String> lost = new TreeSet<>(firstMembers);
                    lost.removeAll(secondMembers);
                    Set<String> gained = new TreeSet<>(secondMembers);
                    gained.removeAll(firstMembers);
                    return Map.of(
                            "first_cluster_members", firstMembers,
                            "gained_co_members", gained,
                            "lost_co_members", lost,
                            "member_stable_type_id", member,
                            "second_cluster_members", secondMembers);
                }
            };
        }
    }

    private static final class ResponsibleEdgeCollection extends AbstractCollection<Map<String, Object>> {
        private final GraphView view;
        private final Set<String> changedMembers;
        private final int size;

        ResponsibleEdgeCollection(GraphView view, Set<String> changedMembers) {
            this.view = view;
            this.changedMembers = changedMembers;
            int count = 0;
            for (EdgeEvidence edge : view.evidenceEdges()) if (accepted(edge)) count++;
            this.size = count;
        }

        @Override public int size() { return size; }
        @Override public java.util.Iterator<Map<String, Object>> iterator() {
            java.util.Iterator<EdgeEvidence> source = view.evidenceEdges().iterator();
            return new java.util.Iterator<>() {
                private EdgeEvidence next = advance();
                private EdgeEvidence advance() {
                    while (source.hasNext()) {
                        EdgeEvidence candidate = source.next();
                        if (accepted(candidate)) return candidate;
                    }
                    return null;
                }
                @Override public boolean hasNext() { return next != null; }
                @Override public Map<String, Object> next() {
                    if (next == null) throw new NoSuchElementException();
                    EdgeEvidence current = next;
                    next = advance();
                    return Map.of(
                            "edge_id", current.edgeId(),
                            "edge_origin", current.origin(),
                            "source_type_id", current.source(),
                            "target_type_id", current.target());
                }
            };
        }

        private boolean accepted(EdgeEvidence edge) {
            return !edge.selfEdge() && (changedMembers.contains(edge.source())
                    || changedMembers.contains(edge.target()));
        }
    }

    private List<String> clusterMembers(Partition partition, String member) {
        Map<String, List<String>> byCluster = clusterMembersByPartition.computeIfAbsent(
                partition.id(), ignored -> {
                    Map<String, List<String>> result = new HashMap<>();
                    for (List<String> cluster : partition.clusters()) {
                        result.put(PartitionGenerator.clusterId(partition.id(), cluster),
                                cluster.stream().sorted().toList());
                    }
                    return result;
                });
        List<String> members = byCluster.get(partition.membership().get(member));
        if (members == null) throw new java.util.NoSuchElementException("No cluster for " + member);
        return members;
    }

    /**
     * Pairwise co-membership Jaccard, counted rather than enumerated. A partition's co-membership
     * pairs are the unordered within-cluster pairs, its clusters are disjoint, and the previous
     * implementation built exactly one string per such pair, so the set sizes are the counts
     * below: each partition contributes one pair per unordered pair of members sharing a cluster,
     * and a pair is common to both partitions exactly when its two members share a cluster in
     * each, which is one unordered pair inside a left-cluster and right-cluster overlap. The
     * counted sizes are the previous set sizes, so the quotient is the identical double.
     */
    private PairJaccard coMembershipJaccard(Partition left, Partition right) {
        long leftPairs = coMembershipPairCount(left);
        long rightPairs = coMembershipPairCount(right);
        Map<String, Integer> rightOrdinal = clusterOrdinals(right);
        long intersection = 0;
        for (List<String> cluster : left.clusters()) {
            Map<Integer, Integer> overlaps = new HashMap<>();
            for (String member : cluster) {
                Integer ordinal = rightOrdinal.get(member);
                if (ordinal == null) throw new IllegalStateException("Partitions cover different nodes");
                overlaps.merge(ordinal, 1, Integer::sum);
            }
            for (int shared : overlaps.values()) intersection += (long) shared * (shared - 1) / 2;
        }
        long union = leftPairs + rightPairs - intersection;
        if (union == 0) return new PairJaccard(1.0, true);
        return new PairJaccard((double) intersection / union, false);
    }

    private long coMembershipPairCount(Partition partition) {
        return coMembershipPairCounts.computeIfAbsent(partition.id(), ignored -> {
            long total = 0;
            for (List<String> cluster : partition.clusters()) {
                total += (long) cluster.size() * (cluster.size() - 1) / 2;
            }
            return total;
        });
    }

    private Map<String, Integer> clusterOrdinals(Partition partition) {
        return clusterOrdinalByPartition.computeIfAbsent(partition.id(), ignored -> {
            Map<String, Integer> result = new HashMap<>();
            for (int ordinal = 0; ordinal < partition.clusters().size(); ordinal++) {
                for (String member : partition.clusters().get(ordinal)) result.put(member, ordinal);
            }
            return result;
        });
    }

    record AnalysisResult(
            List<Map<String, Object>> partitionMetrics,
            Map<String, Map<String, Object>> clusterMetrics,
            Map<String, Object> partitionComparison) {}

    private record SeedPair(Partition left, Partition right) {}
    private record PairJaccard(double value, boolean degenerate) {}
}
