package org.mono2micro.decomposition;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.mono2micro.decomposition.BaselineModel.SymmetricGraph;

/**
 * Small-graph, replay-oriented modularity implementations. Objective deltas are evaluated directly,
 * favoring auditability over large-graph performance.
 */
final class CommunityAlgorithms {
    static final String LOUVAIN_VERSION = "mono2micro-louvain-direct-modularity-1.0.0";
    static final String LEIDEN_VERSION = "mono2micro-leiden-connectivity-refinement-1.0.0";
    static final String OBJECTIVE = "GENERALIZED_NEWMAN_GIRVAN_MODULARITY";
    private static final double EPSILON = 1.0e-12;

    AlgorithmResult louvain(SymmetricGraph graph, long seed, double resolution) {
        return optimize(graph, seed, resolution, false);
    }

    AlgorithmResult leiden(SymmetricGraph graph, long seed, double resolution) {
        return optimize(graph, seed, resolution, true);
    }

    double modularity(SymmetricGraph graph, List<List<String>> clusters, double resolution) {
        return modularity(graph, clusterAssignment(graph, clusters), resolution);
    }

    /**
     * Index-space view of a label-space partition. Only the grouping matters to the objective:
     * it sums over ordered node index pairs whose community identifiers are equal, so renumbering
     * or reordering communities cannot change a single accumulated term.
     */
    int[] clusterAssignment(SymmetricGraph graph, List<List<String>> clusters) {
        Map<String, Integer> assignmentByLabel = new HashMap<>();
        for (int cluster = 0; cluster < clusters.size(); cluster++) {
            for (String member : clusters.get(cluster)) assignmentByLabel.put(member, cluster);
        }
        int[] assignment = new int[graph.size()];
        for (int node = 0; node < graph.size(); node++) {
            Integer cluster = assignmentByLabel.get(graph.labels().get(node));
            if (cluster == null) throw new IllegalArgumentException("Partition omits " + graph.labels().get(node));
            assignment[node] = cluster;
        }
        return assignment;
    }

    double movedNodeModularity(
            SymmetricGraph graph,
            List<List<String>> clusters,
            String node,
            int targetCluster,
            double resolution) {
        return movedNodeModularity(graph, clusterAssignment(graph, clusters), clusters, node,
                targetCluster, resolution);
    }

    /**
     * Objective after moving one node into another cluster, evaluated from a precomputed
     * index-space assignment. Dropping an emptied source cluster and re-sorting the cluster list
     * only renumber communities, which the objective cannot observe, so this is exactly the
     * previous label-space computation without its per-call list rebuild.
     */
    double movedNodeModularity(
            SymmetricGraph graph,
            int[] baseAssignment,
            List<List<String>> clusters,
            String node,
            int targetCluster,
            double resolution) {
        int owner = -1;
        for (int candidate = 0; candidate < clusters.size(); candidate++) {
            if (clusters.get(candidate).contains(node)) { owner = candidate; break; }
        }
        if (owner < 0) throw new IllegalArgumentException("Unknown node " + node);
        int moved = graph.labels().indexOf(node);
        if (moved < 0) throw new IllegalArgumentException("Unknown node " + node);
        int[] assignment = baseAssignment.clone();
        assignment[moved] = targetCluster;
        return modularity(graph, assignment, resolution);
    }

    private AlgorithmResult optimize(SymmetricGraph original, long seed, double resolution, boolean leiden) {
        SymmetricGraph current = original;
        int[] initial = singletonAssignment(current.size());
        int level = 0;
        List<List<String>> finalClusters = current.originalMembers();
        List<Map<String, Object>> levels = new ArrayList<>();
        while (true) {
            MoveResult moved = localMove(current, initial, seed, resolution, level, null);
            int[] accepted = moved.assignment();
            int[] nextInitial = null;
            if (leiden) {
                RefinementResult refinement = refineConnected(current, accepted, seed, resolution, level);
                accepted = refinement.refinedAssignment();
                nextInitial = refinement.aggregateInitialAssignment();
            }
            List<List<String>> clusters = clusters(current, accepted);
            double objective = modularity(current, accepted, resolution);
            Map<String, Object> levelEvidence = new TreeMap<>();
            levelEvidence.put("accepted_moves", moved.acceptedMoves());
            levelEvidence.put("cluster_count", clusters.size());
            levelEvidence.put("level", level);
            levelEvidence.put("objective", objective);
            levelEvidence.put("refinement", leiden ? "CONNECTED_RESTRICTED_LOCAL_MERGE" : "NONE");
            levelEvidence.put("sweeps", moved.sweeps());
            levels.add(levelEvidence);
            finalClusters = clusters;
            if (clusters.size() == current.size()) break;
            SymmetricGraph aggregated = aggregate(current, accepted);
            if (aggregated.size() == current.size()) break;
            current = aggregated;
            initial = leiden ? nextInitial : singletonAssignment(current.size());
            level++;
            if (level > original.size()) throw new IllegalStateException("Community aggregation did not converge");
        }
        if (leiden) finalClusters = splitDisconnectedOriginal(original, finalClusters);
        double finalObjective = modularity(original, finalClusters, resolution);
        return new AlgorithmResult(sortedClusters(finalClusters), finalObjective, List.copyOf(levels));
    }

    private MoveResult localMove(
            SymmetricGraph graph,
            int[] initial,
            long seed,
            double resolution,
            int level,
            int[] parentRestriction) {
        int[] assignment = compact(initial, graph);
        int acceptedMoves = 0;
        int sweep = 0;
        boolean changed;
        do {
            changed = false;
            int[] order = shuffledOrder(graph.size(), mix(seed, level, sweep));
            for (int node : order) {
                int current = assignment[node];
                TreeSet<Integer> candidates = new TreeSet<>();
                candidates.add(current);
                for (int neighbor : graph.neighbors(node)) {
                    if (parentRestriction == null || parentRestriction[node] == parentRestriction[neighbor]) {
                        candidates.add(assignment[neighbor]);
                    }
                }
                int singleton = Arrays.stream(assignment).max().orElse(-1) + 1;
                candidates.add(singleton);
                double currentObjective = modularity(graph, assignment, resolution);
                int best = current;
                double bestObjective = currentObjective;
                // The incumbent signature only decides exact objective ties, so both it and each
                // candidate signature are materialised only when a tie is actually reached. The
                // signature of a community is a pure function of an assignment array and a
                // community identifier, so a deferred signature equals the eager one exactly.
                int[] bestSignatureAssignment = assignment;
                int bestSignatureCommunity = current;
                String bestSignature = null;
                for (int candidate : candidates) {
                    if (candidate == current) continue;
                    int[] proposed = assignment.clone();
                    proposed[node] = candidate;
                    proposed = compact(proposed, graph);
                    double objective = modularity(graph, proposed, resolution);
                    int proposedCommunity = proposed[node];
                    boolean accepted;
                    if (objective > bestObjective + EPSILON) {
                        accepted = true;
                    } else if (Math.abs(objective - bestObjective) <= EPSILON
                            && objective > currentObjective + EPSILON) {
                        if (bestSignature == null) {
                            bestSignature = communitySignature(graph, bestSignatureAssignment,
                                    bestSignatureCommunity);
                        }
                        accepted = communitySignature(graph, proposed, proposedCommunity)
                                .compareTo(bestSignature) < 0;
                    } else {
                        accepted = false;
                    }
                    if (accepted) {
                        bestObjective = objective;
                        best = candidate;
                        bestSignatureAssignment = proposed;
                        bestSignatureCommunity = proposedCommunity;
                        bestSignature = null;
                    }
                }
                if (best != current && bestObjective > currentObjective + EPSILON) {
                    assignment[node] = best;
                    assignment = compact(assignment, graph);
                    acceptedMoves++;
                    changed = true;
                }
            }
            sweep++;
            if (sweep > graph.size() * graph.size() + 1) {
                throw new IllegalStateException("Community local moving did not converge");
            }
        } while (changed);
        return new MoveResult(compact(assignment, graph), sweep, acceptedMoves);
    }

    private RefinementResult refineConnected(
            SymmetricGraph graph, int[] coarse, long seed, double resolution, int level) {
        int[] connected = splitDisconnectedAssignment(graph, coarse);
        int[] refinementSeed = singletonAssignment(graph.size());
        MoveResult merged = localMove(graph, refinementSeed,
                seed ^ 0x4c454944454eL, resolution, level, connected);
        int[] candidate = merged.assignment();
        // Restricted local moves may never merge nodes from different coarse connected subsets.
        Map<Integer, Integer> candidateParent = new HashMap<>();
        for (int node = 0; node < graph.size(); node++) {
            Integer previous = candidateParent.putIfAbsent(candidate[node], connected[node]);
            if (previous != null && previous != connected[node]) {
                throw new IllegalStateException("Leiden refinement crossed a coarse community");
            }
        }
        int[] refined = splitDisconnectedAssignment(graph, candidate);
        int refinedCount = Arrays.stream(refined).max().orElse(-1) + 1;
        int[] aggregateInitial = new int[refinedCount];
        Arrays.fill(aggregateInitial, -1);
        for (int node = 0; node < graph.size(); node++) {
            int refinedCommunity = refined[node];
            if (aggregateInitial[refinedCommunity] < 0) aggregateInitial[refinedCommunity] = connected[node];
            else if (aggregateInitial[refinedCommunity] != connected[node]) {
                throw new IllegalStateException("Leiden refined community has multiple coarse parents");
            }
        }
        return new RefinementResult(refined, aggregateInitial);
    }

    private int[] splitDisconnectedAssignment(SymmetricGraph graph, int[] assignment) {
        int[] result = new int[graph.size()];
        Arrays.fill(result, -1);
        int next = 0;
        for (int community : Arrays.stream(assignment).distinct().sorted().toArray()) {
            Set<Integer> allowed = new TreeSet<>();
            for (int node = 0; node < graph.size(); node++) if (assignment[node] == community) allowed.add(node);
            while (!allowed.isEmpty()) {
                int root = allowed.iterator().next();
                Deque<Integer> queue = new ArrayDeque<>();
                queue.add(root);
                allowed.remove(root);
                result[root] = next;
                while (!queue.isEmpty()) {
                    int current = queue.removeFirst();
                    for (int neighbor : graph.neighbors(current)) {
                        if (allowed.remove(neighbor)) {
                            result[neighbor] = next;
                            queue.addLast(neighbor);
                        }
                    }
                }
                next++;
            }
        }
        return compact(result, graph);
    }

    private List<List<String>> splitDisconnectedOriginal(
            SymmetricGraph graph, List<List<String>> clusters) {
        Map<String, Integer> indexes = new HashMap<>();
        for (int node = 0; node < graph.size(); node++) indexes.put(graph.labels().get(node), node);
        List<List<String>> result = new ArrayList<>();
        for (List<String> cluster : clusters) {
            Set<String> remaining = new TreeSet<>(cluster);
            while (!remaining.isEmpty()) {
                String root = remaining.iterator().next();
                List<String> component = new ArrayList<>();
                Deque<String> queue = new ArrayDeque<>();
                remaining.remove(root);
                queue.add(root);
                while (!queue.isEmpty()) {
                    String current = queue.removeFirst();
                    component.add(current);
                    int currentIndex = indexes.get(current);
                    List<String> neighbors = graph.neighbors(currentIndex).stream()
                            .map(index -> graph.labels().get(index)).sorted().toList();
                    for (String neighbor : neighbors) {
                        if (remaining.remove(neighbor)) queue.addLast(neighbor);
                    }
                }
                component.sort(String::compareTo);
                result.add(List.copyOf(component));
            }
        }
        return sortedClusters(result);
    }

    private SymmetricGraph aggregate(SymmetricGraph graph, int[] assignment) {
        int[] compact = compact(assignment, graph);
        int count = Arrays.stream(compact).max().orElse(-1) + 1;
        @SuppressWarnings("unchecked")
        Map<Integer, Double>[] rows = new Map[count];
        for (int community = 0; community < count; community++) rows[community] = new TreeMap<>();
        List<List<String>> members = new ArrayList<>();
        for (int community = 0; community < count; community++) members.add(new ArrayList<>());
        for (int source = 0; source < graph.size(); source++) {
            members.get(compact[source]).addAll(graph.originalMembers().get(source));
            int[] targets = graph.nonZeroTargets(source);
            double[] weights = graph.nonZeroWeights(source);
            for (int index = 0; index < targets.length; index++) {
                rows[compact[source]].merge(compact[targets[index]], weights[index], Double::sum);
            }
        }
        List<String> labels = new ArrayList<>();
        for (List<String> group : members) {
            group.sort(String::compareTo);
            labels.add(group.getFirst());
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
        return new SymmetricGraph(List.copyOf(labels), members.stream().map(List::copyOf).toList(),
                targets, weights);
    }

    /**
     * Generalized Newman-Girvan modularity. The accumulation visits exactly the ordered index
     * pairs whose communities are equal, in ascending source then ascending target order, which
     * is the term sequence the previous full quadratic scan produced; only pairs that contributed
     * nothing because their communities differed are no longer visited. Floating point
     * association is therefore unchanged.
     */
    private double modularity(SymmetricGraph graph, int[] assignment, double resolution) {
        double totalDegree = graph.totalDegree();
        if (totalDegree == 0) return 0.0;
        double[] degrees = graph.degrees();
        int[][] members = membersByCommunity(assignment);
        double sum = 0;
        for (int source = 0; source < graph.size(); source++) {
            double scaledSourceDegree = resolution * degrees[source];
            for (int target : members[assignment[source]]) {
                sum += graph.weight(source, target) - scaledSourceDegree * degrees[target] / totalDegree;
            }
        }
        return normalizeZero(sum / totalDegree);
    }

    /** Ascending node indices of every community, so the objective can skip differing pairs. */
    private int[][] membersByCommunity(int[] assignment) {
        int highest = -1;
        for (int community : assignment) {
            if (community < 0) throw new IllegalStateException("Negative community identifier");
            if (community > highest) highest = community;
        }
        int[] counts = new int[highest + 1];
        for (int community : assignment) counts[community]++;
        int[][] members = new int[highest + 1][];
        for (int community = 0; community <= highest; community++) {
            members[community] = new int[counts[community]];
        }
        int[] next = new int[highest + 1];
        for (int node = 0; node < assignment.length; node++) {
            int community = assignment[node];
            members[community][next[community]++] = node;
        }
        return members;
    }

    private List<List<String>> clusters(SymmetricGraph graph, int[] assignment) {
        Map<Integer, List<String>> groups = new TreeMap<>();
        for (int node = 0; node < graph.size(); node++) {
            groups.computeIfAbsent(assignment[node], ignored -> new ArrayList<>())
                    .addAll(graph.originalMembers().get(node));
        }
        return sortedClusters(groups.values().stream().toList());
    }

    /**
     * Renumbers communities in ascending signature order, where a signature is a community's
     * sorted original members joined by NUL. Communities partition a set of distinct member
     * identifiers, so their smallest members differ and comparing joined signatures always
     * decides on that first element: NUL sorts below every character a member identifier can
     * carry, so a signature whose first member is a proper prefix of another's still sorts first,
     * which is exactly how the shorter member identifier compares. Ordering by the smallest
     * member is therefore the same order without building any signature string.
     */
    private int[] compact(int[] assignment, SymmetricGraph graph) {
        Map<Integer, String> smallestMember = new HashMap<>();
        for (int node = 0; node < assignment.length; node++) {
            smallestMember.merge(assignment[node], graph.minimumOriginalMember(node),
                    (present, value) -> present.compareTo(value) <= 0 ? present : value);
        }
        List<Integer> ordered = smallestMember.keySet().stream()
                .sorted(Comparator.comparing(smallestMember::get)).toList();
        Map<Integer, Integer> replacements = new HashMap<>();
        for (int index = 0; index < ordered.size(); index++) replacements.put(ordered.get(index), index);
        int[] result = assignment.clone();
        for (int index = 0; index < result.length; index++) result[index] = replacements.get(result[index]);
        return result;
    }

    private String communitySignature(SymmetricGraph graph, int[] assignment, int community) {
        List<String> members = new ArrayList<>();
        for (int node = 0; node < graph.size(); node++) {
            if (assignment[node] == community) members.addAll(graph.originalMembers().get(node));
        }
        members.sort(String::compareTo);
        return String.join("\u0000", members);
    }

    private int[] singletonAssignment(int count) {
        int[] result = new int[count];
        for (int index = 0; index < count; index++) result[index] = index;
        return result;
    }

    private int[] shuffledOrder(int count, long seed) {
        int[] order = singletonAssignment(count);
        Random random = new Random(seed);
        for (int index = count - 1; index > 0; index--) {
            int other = random.nextInt(index + 1);
            int value = order[index];
            order[index] = order[other];
            order[other] = value;
        }
        return order;
    }

    private long mix(long seed, int level, int sweep) {
        long value = seed ^ (0x9e3779b97f4a7c15L * (level + 1L));
        value ^= 0xbf58476d1ce4e5b9L * (sweep + 1L);
        return value ^ (value >>> 31);
    }

    private List<List<String>> sortedClusters(List<? extends List<String>> input) {
        return input.stream().map(cluster -> cluster.stream().sorted().toList())
                .sorted(Comparator.comparing(cluster -> String.join("\u0000", cluster))).toList();
    }

    private double normalizeZero(double value) {
        return Math.abs(value) < EPSILON ? 0.0 : value;
    }

    record AlgorithmResult(
            List<List<String>> clusters,
            double objectiveValue,
            List<Map<String, Object>> levels) {}

    private record MoveResult(int[] assignment, int sweeps, int acceptedMoves) {}
    private record RefinementResult(int[] refinedAssignment, int[] aggregateInitialAssignment) {}
}
