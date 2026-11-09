package org.mono2micro.decomposition;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class BaselineModel {
    static final String DECLARED_CALL = "DECLARED_CALL";
    static final String RECEIVER_DEPENDENCY = "RECEIVER_DEPENDENCY";

    private BaselineModel() {}

    record SourceEvidence(
            String inventoryFile,
            String inventoryJsonPointer,
            List<String> sourceFileIds,
            List<String> sourceFilePaths,
            Map<String, Object> representativeDeclaration) {}

    record NodeInfo(
            String id,
            String qualifiedName,
            String declarationKind,
            String packageLabel,
            SourceEvidence sourceEvidence) {}

    record EdgeEvidence(
            String edgeId,
            String sourceEdgeId,
            String origin,
            String source,
            String target,
            String invocationSiteId,
            String callerExecutableId,
            String declaredTargetDescriptor,
            String declaredTargetStatus,
            String sourceFileId,
            String sourceFilePath,
            JsonNode sourceSpan,
            String exactSourceSlice,
            String nativeEvidenceReference,
            String receiverReason,
            JsonNode receiverProvenance) {
        boolean selfEdge() {
            return source.equals(target);
        }
    }

    record ExternalCall(String callerTypeId, String declaringType, String edgeId) {}

    record InvocationEvidence(
            String id,
            String sourceFileId,
            String sourceFilePath,
            JsonNode sourceSpan,
            String exactSourceSlice,
            String nativeEvidenceReference) {}

    record InputAuthority(
            String projectionRoot,
            String projectionHash,
            String canonicalBundleHash,
            String schemaVersion,
            String subjectCommit,
            Map<String, String> graphHashes,
            Map<String, Long> edgeOriginCounts,
            Map<String, Long> inputCounts,
            String nodeUniverseHash,
            Map<String, Object> validation) {}

    record BaselineInput(
            InputAuthority authority,
            List<NodeInfo> nodes,
            List<EdgeEvidence> edges,
            List<ExternalCall> externalCalls,
            Map<String, InvocationEvidence> invocations) {}

    record DirectedPair(String source, String target) implements Comparable<DirectedPair> {
        @Override public int compareTo(DirectedPair other) {
            int sourceComparison = source.compareTo(other.source);
            return sourceComparison != 0 ? sourceComparison : target.compareTo(other.target);
        }
    }

    record GraphView(
            String id,
            String channel,
            String strength,
            List<String> nodes,
            List<EdgeEvidence> evidenceEdges,
            Map<DirectedPair, Double> directedWeights,
            Map<DirectedPair, Map<String, Long>> directedOriginCounts,
            boolean symmetrizedForCommunity) {}

    record AlgorithmAssignment(
            String algorithm,
            String algorithmVersion,
            String graphView,
            Long seed,
            Double resolution,
            String objective,
            Double objectiveValue,
            String ordering,
            Map<String, Object> configuration) {}

    record Partition(
            String id,
            AlgorithmAssignment assignment,
            List<List<String>> clusters,
            Map<String, String> membership,
            Map<String, Object> controlEvidence) {}

    /**
     * Undirected community-adapter graph. Degrees, the total degree, neighbour sets, and the
     * lexicographically smallest original member of each node are derived purely from the
     * ordered sparse adjacency and the member lists, so they are computed once per instance and reused.
     * The accumulation order of every derived sum is identical to the previous per-call
     * computation, so cached and recomputed values are bit-identical.
     */
    static final class SymmetricGraph {
        private final List<String> labels;
        private final List<List<String>> originalMembers;
        private final int[][] targets;
        private final double[][] weights;
        private final double[] degrees;
        private final double totalDegree;
        private final Set<Integer>[] neighbors;
        private final String[] minimumOriginalMembers;

        @SuppressWarnings("unchecked")
        SymmetricGraph(List<String> labels, List<List<String>> originalMembers, double[][] adjacency) {
            this(labels, originalMembers, sparseTargets(adjacency), sparseWeights(adjacency));
        }

        SymmetricGraph(
                List<String> labels, List<List<String>> originalMembers, int[][] targets, double[][] weights) {
            this.labels = labels;
            this.originalMembers = originalMembers;
            int count = labels.size();
            if (targets.length != count || weights.length != count) {
                throw new IllegalArgumentException("Sparse adjacency row count does not match labels");
            }
            this.targets = new int[count][];
            this.weights = new double[count][];
            this.degrees = new double[count];
            for (int node = 0; node < count; node++) {
                if (targets[node].length != weights[node].length) {
                    throw new IllegalArgumentException("Sparse adjacency target/weight length mismatch");
                }
                this.targets[node] = targets[node].clone();
                this.weights[node] = weights[node].clone();
                double result = 0;
                int previous = -1;
                for (int index = 0; index < this.targets[node].length; index++) {
                    int target = this.targets[node][index];
                    double weight = this.weights[node][index];
                    if (target <= previous || target < 0 || target >= count || weight == 0.0) {
                        throw new IllegalArgumentException("Sparse adjacency rows must be ordered and nonzero");
                    }
                    previous = target;
                    result += weight;
                }
                this.degrees[node] = result;
            }
            double total = 0;
            for (int node = 0; node < count; node++) total += this.degrees[node];
            this.totalDegree = total;
            this.neighbors = new Set[count];
            this.minimumOriginalMembers = new String[count];
        }

        List<String> labels() { return labels; }
        List<List<String>> originalMembers() { return originalMembers; }
        double[] degrees() { return degrees; }
        int size() { return labels.size(); }
        double degree(int node) { return degrees[node]; }
        double totalDegree() { return totalDegree; }
        int[] nonZeroTargets(int node) { return targets[node]; }
        double[] nonZeroWeights(int node) { return weights[node]; }

        double weight(int source, int target) {
            int index = Arrays.binarySearch(targets[source], target);
            return index < 0 ? 0.0 : weights[source][index];
        }

        long storedWeightCount() {
            long count = 0;
            for (int[] row : targets) count += row.length;
            return count;
        }

        Set<Integer> neighbors(int node) {
            Set<Integer> cached = neighbors[node];
            if (cached != null) return cached;
            java.util.TreeSet<Integer> result = new java.util.TreeSet<>();
            for (int index = 0; index < targets[node].length; index++) {
                int other = targets[node][index];
                if (other != node && weights[node][index] > 0) result.add(other);
            }
            Set<Integer> value = java.util.Collections.unmodifiableSet(result);
            neighbors[node] = value;
            return value;
        }

        /** The smallest original member of a node, which orders communities identically to the
         * joined member signature because communities partition a set of distinct members. */
        String minimumOriginalMember(int node) {
            String cached = minimumOriginalMembers[node];
            if (cached != null) return cached;
            String smallest = null;
            for (String member : originalMembers.get(node)) {
                if (smallest == null || member.compareTo(smallest) < 0) smallest = member;
            }
            if (smallest == null) throw new IllegalStateException("Graph node has no original member");
            minimumOriginalMembers[node] = smallest;
            return smallest;
        }

        private static int[][] sparseTargets(double[][] adjacency) {
            int[][] result = new int[adjacency.length][];
            for (int source = 0; source < adjacency.length; source++) {
                int count = 0;
                for (double weight : adjacency[source]) if (weight != 0.0) count++;
                int[] row = new int[count];
                int next = 0;
                for (int target = 0; target < adjacency[source].length; target++) {
                    if (adjacency[source][target] != 0.0) row[next++] = target;
                }
                result[source] = row;
            }
            return result;
        }

        private static double[][] sparseWeights(double[][] adjacency) {
            double[][] result = new double[adjacency.length][];
            for (int source = 0; source < adjacency.length; source++) {
                int count = 0;
                for (double weight : adjacency[source]) if (weight != 0.0) count++;
                double[] row = new double[count];
                int next = 0;
                for (double weight : adjacency[source]) if (weight != 0.0) row[next++] = weight;
                result[source] = row;
            }
            return result;
        }
    }
}
