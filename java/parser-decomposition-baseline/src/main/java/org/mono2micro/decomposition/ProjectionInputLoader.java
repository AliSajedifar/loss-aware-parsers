package org.mono2micro.decomposition;

import static org.mono2micro.decomposition.BaselineModel.DECLARED_CALL;
import static org.mono2micro.decomposition.BaselineModel.RECEIVER_DEPENDENCY;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.mono2micro.decomposition.BaselineModel.BaselineInput;
import org.mono2micro.decomposition.BaselineModel.EdgeEvidence;
import org.mono2micro.decomposition.BaselineModel.ExternalCall;
import org.mono2micro.decomposition.BaselineModel.InputAuthority;
import org.mono2micro.decomposition.BaselineModel.InvocationEvidence;
import org.mono2micro.decomposition.BaselineModel.NodeInfo;
import org.mono2micro.decomposition.BaselineModel.SourceEvidence;

/** Reads and closes a decomposition input without loading parser or frontend code. */
final class ProjectionInputLoader {
    private static final Set<String> REQUIRED_CHECKSUM_FILES = Set.of(
            "projection-validation.json",
            "derived/project-structure.json",
            "derived/methods.jsonl",
            "derived/invocations.jsonl",
            "derived/method-dependencies.jsonl",
            "derived/class-dependencies.jsonl",
            "derived/package-dependencies.jsonl",
            "derived/receiver-dependencies.jsonl",
            "derived/receiver-class-dependencies.jsonl",
            "derived/receiver-package-dependencies.jsonl",
            "derived/architectural-dependencies.jsonl",
            "derived/architectural-class-dependencies.jsonl",
            "derived/architectural-package-dependencies.jsonl");
    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}");

    BaselineInput load(Path inputRoot, int expectedNodeCount) throws Exception {
        Path root = inputRoot.toAbsolutePath().normalize();
        require(Files.isDirectory(root), "Projection root is missing: " + root);
        Map<String, String> checksums = verifyChecksums(root);
        JsonNode validation = BaselineJson.JSON.readTree(root.resolve("projection-validation.json").toFile());
        require("PASS".equals(validation.path("overall_status").asText()), "Projection validation is not PASS");
        require(validation.path("canonical_bundle_unchanged").asBoolean(), "Canonical bundle was not preserved");
        require(validation.path("declared_graph_unchanged").asBoolean(), "Declared graph was not preserved");
        require(validation.path("silent_loss_count").asLong(-1) == 0, "Silent loss is nonzero");
        require("2.1".equals(validation.path("schema_version").asText()), "Expected Schema 2.1");

        Path derived = root.resolve("derived");
        JsonNode structure = BaselineJson.JSON.readTree(derived.resolve("project-structure.json").toFile());
        Map<String, MethodRow> methodsById = new LinkedHashMap<>();
        Map<String, List<MethodRow>> methodsByType = new HashMap<>();
        BaselineJson.forEachJsonLine(derived.resolve("methods.jsonl"), row -> {
            MethodRow method = methodRow(row);
            require(methodsById.put(method.id(), method) == null, "Duplicate method ID: " + method.id());
            methodsByType.computeIfAbsent(method.ownerTypeId(), ignored -> new ArrayList<>()).add(method);
        });
        List<NodeInfo> nodes = readNodeUniverse(structure, methodsByType, expectedNodeCount);
        Set<String> nodeIds = new TreeSet<>();
        nodes.forEach(node -> nodeIds.add(node.id()));
        Map<String, InvocationEvidence> invocations = readInvocations(derived.resolve("invocations.jsonl"));
        Map<String, MethodEdgeRow> methodEdgesById = readMethodRows(
                derived.resolve("method-dependencies.jsonl"), nodeIds, methodsById, invocations);
        Map<String, ReceiverEdgeRow> receiverEdgesById = readReceiverRows(
                derived.resolve("receiver-dependencies.jsonl"), nodeIds, methodsById, invocations);
        List<EdgeEvidence> edges = readAndValidateArchitecturalEdges(
                derived.resolve("architectural-dependencies.jsonl"), nodeIds, methodsById, invocations,
                methodEdgesById, receiverEdgesById);
        validateAuthoritativeUnion(methodEdgesById.values(), receiverEdgesById.values(), edges);
        validateClassAggregates(derived.resolve("architectural-class-dependencies.jsonl"), edges);
        validatePackageAggregates(derived.resolve("architectural-package-dependencies.jsonl"), edges, nodes);

        Map<String, Long> originCounts = new TreeMap<>();
        edges.forEach(edge -> originCounts.merge(edge.origin(), 1L, Long::sum));
        require(originCounts.getOrDefault(DECLARED_CALL, 0L)
                        == validation.at("/resolution_counts/RESOLVED_LOCAL").asLong(),
                "Declared occurrence count does not reconcile");
        require(originCounts.getOrDefault(RECEIVER_DEPENDENCY, 0L)
                        == validation.at("/counts/receiver_dependencies").asLong(),
                "Receiver occurrence count does not reconcile");
        require(edges.size() == validation.at("/counts/architectural_dependencies").asInt(),
                "Architectural occurrence count does not reconcile");

        List<ExternalCall> externalCalls = readExternalCalls(methodEdgesById.values());
        List<String> orderedNodeIds = nodes.stream().map(NodeInfo::id).toList();
        String universeHash = BaselineJson.stableHash(orderedNodeIds);
        Map<String, String> graphHashes = new TreeMap<>();
        checksums.forEach((name, hash) -> {
            if (name.endsWith("dependencies.jsonl") || name.endsWith("project-structure.json")
                    || name.endsWith("methods.jsonl") || name.endsWith("invocations.jsonl")) {
                graphHashes.put(name, hash);
            }
        });
        Map<String, Long> inputCounts = new TreeMap<>();
        inputCounts.put("architectural_occurrences", (long) edges.size());
        inputCounts.put("declared_all_state_occurrences", (long) methodEdgesById.size());
        inputCounts.put("external_declared_occurrences", (long) externalCalls.size());
        inputCounts.put("included_local_types", (long) nodes.size());
        inputCounts.put("invocations", (long) invocations.size());
        inputCounts.put("methods", (long) methodsById.size());

        Map<String, Object> gate = new TreeMap<>();
        gate.put("all_expected_local_types_included", nodes.size() == expectedNodeCount);
        gate.put("all_edges_close_to_evidence", true);
        gate.put("all_projection_checksums_verified", true);
        gate.put("duplicate_node_count", 0);
        gate.put("node_generation_basis", "PROJECT_STRUCTURE_INCLUDED_TYPE_RECORDS_BY_STABLE_ID");
        gate.put("package_based_node_generation", false);
        gate.put("package_feature_used_by_algorithms", false);
        gate.put("projection_validation_status", "PASS");
        gate.put("schema_unchanged", true);

        InputAuthority authority = new InputAuthority(
                portableRoot(inputRoot),
                BaselineJson.sha256(root.resolve("SHA256SUMS")),
                validation.path("canonical_bundle_sha256").asText(),
                validation.path("schema_version").asText(),
                subjectCommit(root),
                Map.copyOf(graphHashes), Map.copyOf(originCounts), Map.copyOf(inputCounts),
                universeHash, Map.copyOf(gate));
        return new BaselineInput(authority, List.copyOf(nodes), List.copyOf(edges),
                List.copyOf(externalCalls), Map.copyOf(invocations));
    }

    private Map<String, String> verifyChecksums(Path root) throws IOException {
        Path manifest = root.resolve("SHA256SUMS");
        require(Files.isRegularFile(manifest), "Projection SHA256SUMS is missing");
        Map<String, String> result = new TreeMap<>();
        for (String line : Files.readAllLines(manifest, StandardCharsets.UTF_8)) {
            if (line.isBlank()) continue;
            String[] parts = line.split("  ", 2);
            require(parts.length == 2 && parts[0].matches("[0-9a-f]{64}"), "Malformed checksum row: " + line);
            String relative = parts[1].replace('\\', '/');
            Path file = root.resolve(relative).normalize();
            require(file.startsWith(root) && Files.isRegularFile(file), "Unsafe or missing checksum target: " + relative);
            require(parts[0].equals(BaselineJson.sha256(file)), "Projection checksum mismatch: " + relative);
            require(result.put(relative, parts[0]) == null, "Duplicate checksum target: " + relative);
        }
        require(result.keySet().containsAll(REQUIRED_CHECKSUM_FILES), "Projection checksum manifest is incomplete");
        return result;
    }

    private List<NodeInfo> readNodeUniverse(
            JsonNode structure, Map<String, List<MethodRow>> methodsByType, int expectedNodeCount) {
        List<NodeInfo> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        JsonNode packages = structure.path("packages");
        for (int packageIndex = 0; packageIndex < packages.size(); packageIndex++) {
            JsonNode packageRow = packages.get(packageIndex);
            JsonNode types = packageRow.path("types");
            for (int typeIndex = 0; typeIndex < types.size(); typeIndex++) {
                JsonNode type = types.get(typeIndex);
                String id = requiredText(type, "type_id", "type inventory");
                require(seen.add(id), "Duplicate type node: " + id);
                String pointer = "/packages/" + packageIndex + "/types/" + typeIndex;
                SourceEvidence sourceEvidence = sourceEvidence(pointer, methodsByType.getOrDefault(id, List.of()));
                result.add(new NodeInfo(id,
                        requiredText(type, "qualified_name", "type inventory"),
                        requiredText(type, "declaration_kind", "type inventory"),
                        packageRow.path("name").asText(), sourceEvidence));
            }
        }
        result.sort(java.util.Comparator.comparing(NodeInfo::id));
        require(result.size() == expectedNodeCount,
                "Expected " + expectedNodeCount + " included local types but found " + result.size());
        require(result.size() == structure.path("type_count").asInt(-1), "Project type count does not reconcile");
        return result;
    }

    private SourceEvidence sourceEvidence(String pointer, List<MethodRow> methods) {
        TreeSet<String> fileIds = new TreeSet<>();
        TreeSet<String> paths = new TreeSet<>();
        methods.forEach(method -> {
            if (method.fileId() != null) fileIds.add(method.fileId());
            if (method.filePath() != null) paths.add(method.filePath());
        });
        Map<String, Object> representative = new TreeMap<>();
        methods.stream().filter(method -> !method.implicit())
                .min(java.util.Comparator.comparing(MethodRow::id))
                .or(() -> methods.stream().min(java.util.Comparator.comparing(MethodRow::id)))
                .ifPresent(method -> {
                    representative.put("declaration_span", method.declarationSpan());
                    representative.put("exact_source_slice", method.exactSourceSlice());
                    representative.put("method_id", method.id());
                });
        return new SourceEvidence("derived/project-structure.json", pointer,
                List.copyOf(fileIds), List.copyOf(paths), Map.copyOf(representative));
    }

    private MethodRow methodRow(JsonNode row) {
        return new MethodRow(requiredText(row, "method_id", "method"),
                requiredText(row, "owner_type_id", "method"),
                row.hasNonNull("file_id") ? row.path("file_id").asText() : null,
                row.hasNonNull("file_path") ? row.path("file_path").asText() : null,
                row.path("implicit").asBoolean(), row.path("declaration_span").deepCopy(),
                row.path("exact_source_slice").asText());
    }

    private Map<String, InvocationEvidence> readInvocations(Path path) throws IOException {
        Map<String, InvocationEvidence> result = new LinkedHashMap<>();
        BaselineJson.forEachJsonLine(path, row -> {
            String id = requiredText(row, "invocation_site_id", "invocation");
            InvocationEvidence value = new InvocationEvidence(id, row.path("file_id").asText(),
                    row.path("file_path").asText(), row.path("span").deepCopy(),
                    row.path("exact_source_slice").asText(), row.path("native_evidence_reference").asText());
            require(result.put(id, value) == null, "Duplicate invocation ID: " + id);
        });
        return result;
    }

    private Map<String, MethodEdgeRow> readMethodRows(
            Path path, Set<String> nodes, Map<String, MethodRow> methods,
            Map<String, InvocationEvidence> sites) throws IOException {
        Map<String, MethodEdgeRow> result = new LinkedHashMap<>();
        BaselineJson.forEachJsonLine(path, row -> {
            String callerType = requiredText(row, "caller_type_id", "method edge");
            require(nodes.contains(callerType), "Method edge caller does not close: " + callerType);
            String callerMethod = requiredText(row, "caller_method_id", "method edge");
            require(methods.containsKey(callerMethod), "Method edge caller executable does not close: " + callerMethod);
            String site = requiredText(row, "invocation_site_id", "method edge");
            require(sites.containsKey(site), "Method edge invocation does not close: " + site);
            require(site.equals(sites.get(site).id()), "Invocation ID mismatch");
            String status = row.path("resolution_status").asText();
            String target = row.path("target_declaring_type_reference").path("stable_id").asText();
            String targetMethod = row.path("target_method_id").asText();
            if ("RESOLVED_LOCAL".equals(status)) {
                require(nodes.contains(target), "Local declared target type does not close: " + target);
                require(methods.containsKey(targetMethod), "Local declared target method does not close: " + targetMethod);
                require(target.equals(methods.get(targetMethod).ownerTypeId()),
                        "Declared target method owner mismatch: " + targetMethod);
            }
            String id = requiredText(row, "edge_id", "method edge");
            MethodEdgeRow value = new MethodEdgeRow(id, callerType, callerMethod, site, status, target,
                    targetMethod, row.path("target_declaring_type_reference").path("descriptor").asText());
            require(result.put(id, value) == null, "Duplicate method edge ID: " + id);
        });
        return result;
    }

    private Map<String, ReceiverEdgeRow> readReceiverRows(
            Path path, Set<String> nodes, Map<String, MethodRow> methods,
            Map<String, InvocationEvidence> sites) throws IOException {
        Map<String, ReceiverEdgeRow> result = new LinkedHashMap<>();
        BaselineJson.forEachJsonLine(path, row -> {
            require(RECEIVER_DEPENDENCY.equals(row.path("edge_origin").asText()), "Unknown receiver edge origin");
            String source = requiredText(row, "caller_type_id", "receiver edge");
            String target = requiredText(row, "receiver_type_id", "receiver edge");
            require(nodes.contains(source) && nodes.contains(target), "Receiver edge endpoints do not close");
            require(methods.containsKey(requiredText(row, "caller_executable_id", "receiver edge")),
                    "Receiver caller executable does not close");
            String site = requiredText(row, "invocation_site_id", "receiver edge");
            require(sites.containsKey(site), "Receiver invocation does not close: " + site);
            require(target.equals(row.path("receiver_provenance").path("type_entity_id").asText()),
                    "Receiver type provenance does not close");
            require("INCLUDED".equals(row.path("receiver_provenance").path("type_entity_inclusion_state").asText()),
                    "Receiver type is not included");
            String id = requiredText(row, "edge_id", "receiver edge");
            ReceiverEdgeRow value = new ReceiverEdgeRow(id, source, target,
                    requiredText(row, "caller_executable_id", "receiver edge"), site,
                    row.path("reason").asText(), row.path("receiver_provenance").deepCopy());
            require(result.put(id, value) == null, "Duplicate receiver edge ID: " + id);
        });
        return result;
    }

    private List<EdgeEvidence> readAndValidateArchitecturalEdges(
            Path path,
            Set<String> nodes,
            Map<String, MethodRow> methods,
            Map<String, InvocationEvidence> sites,
            Map<String, MethodEdgeRow> methodEdges,
            Map<String, ReceiverEdgeRow> receiverEdges) throws IOException {
        List<EdgeEvidence> result = new ArrayList<>();
        Set<String> edgeIds = new HashSet<>();
        BaselineJson.forEachJsonLine(path, row -> {
            String edgeId = requiredText(row, "edge_id", "architectural edge");
            require(edgeIds.add(edgeId), "Duplicate architectural edge: " + edgeId);
            String source = requiredText(row, "caller_type_id", "architectural edge");
            String target = requiredText(row, "coupled_type_id", "architectural edge");
            require(nodes.contains(source) && nodes.contains(target), "Architectural edge endpoints do not close: " + edgeId);
            String origin = requiredText(row, "edge_origin", "architectural edge");
            require(Set.of(DECLARED_CALL, RECEIVER_DEPENDENCY).contains(origin), "Unknown edge origin: " + origin);
            String sourceEdge = requiredText(row, "source_edge_id", "architectural edge");
            MethodEdgeRow methodOrigin = DECLARED_CALL.equals(origin) ? methodEdges.get(sourceEdge) : null;
            ReceiverEdgeRow receiverOrigin = RECEIVER_DEPENDENCY.equals(origin) ? receiverEdges.get(sourceEdge) : null;
            require(methodOrigin != null || receiverOrigin != null,
                    "Architectural source edge does not close: " + sourceEdge);
            String siteId = requiredText(row, "invocation_site_id", "architectural edge");
            InvocationEvidence invocation = sites.get(siteId);
            require(invocation != null, "Architectural invocation does not close: " + siteId);
            require(siteId.equals(methodOrigin != null ? methodOrigin.invocationSiteId()
                    : receiverOrigin.invocationSiteId()), "Source-edge invocation mismatch: " + edgeId);
            String caller = requiredText(row, "caller_executable_id", "architectural edge");
            require(methods.containsKey(caller), "Architectural caller executable does not close: " + caller);
            if (DECLARED_CALL.equals(origin)) {
                require("RESOLVED_LOCAL".equals(methodOrigin.resolutionStatus()),
                        "Declared architectural edge is not resolved local: " + edgeId);
                require(target.equals(methodOrigin.targetTypeId()),
                        "Declared architectural target mismatch: " + edgeId);
            } else {
                require(target.equals(receiverOrigin.receiverTypeId()),
                        "Receiver architectural target mismatch: " + edgeId);
            }
            result.add(new EdgeEvidence(edgeId, sourceEdge, origin, source, target, siteId, caller,
                    row.path("declared_java_target_reference").path("descriptor").asText(),
                    row.path("declared_target_resolution_status").asText(),
                    invocation.sourceFileId(), invocation.sourceFilePath(), invocation.sourceSpan(),
                    invocation.exactSourceSlice(), invocation.nativeEvidenceReference(),
                    RECEIVER_DEPENDENCY.equals(origin) ? receiverOrigin.reason() : null,
                    RECEIVER_DEPENDENCY.equals(origin)
                            ? receiverOrigin.receiverProvenance() : null));
        });
        result.sort(java.util.Comparator.comparing(EdgeEvidence::edgeId));
        return result;
    }

    private void validateAuthoritativeUnion(
            java.util.Collection<MethodEdgeRow> methodRows,
            java.util.Collection<ReceiverEdgeRow> receiverRows,
            List<EdgeEvidence> architectural) {
        Set<String> expected = new TreeSet<>();
        methodRows.stream().filter(row -> "RESOLVED_LOCAL".equals(row.resolutionStatus()))
                .forEach(row -> expected.add(row.id()));
        receiverRows.forEach(row -> expected.add(row.id()));
        Set<String> actual = new TreeSet<>();
        architectural.forEach(edge -> actual.add(edge.sourceEdgeId()));
        require(expected.equals(actual), "Architectural graph is not the exact declared-local/receiver union");
        require(actual.size() == architectural.size(), "Architectural occurrences reuse a source edge");
    }

    private void validateClassAggregates(Path path, List<EdgeEvidence> edges) throws IOException {
        Map<String, List<EdgeEvidence>> expected = new TreeMap<>();
        edges.forEach(edge -> expected.computeIfAbsent(
                edge.source() + "\u0000" + edge.target() + "\u0000" + edge.origin(), ignored -> new ArrayList<>())
                .add(edge));
        List<JsonNode> rows = BaselineJson.readJsonLines(path);
        require(rows.size() == expected.size(), "Architectural class aggregate row count mismatch");
        for (JsonNode row : rows) {
            String key = row.path("caller_type_id").asText() + "\u0000"
                    + row.path("coupled_type_id").asText() + "\u0000" + row.path("edge_origin").asText();
            List<EdgeEvidence> occurrences = expected.remove(key);
            require(occurrences != null, "Unexpected architectural class aggregate: " + row.path("edge_id").asText());
            require(row.path("invocation_count").asInt(-1) == occurrences.size(), "Class aggregate count mismatch");
            Set<String> ids = new TreeSet<>();
            row.path("architectural_occurrence_edge_ids").forEach(value -> ids.add(value.asText()));
            Set<String> expectedIds = new TreeSet<>(occurrences.stream().map(EdgeEvidence::edgeId).toList());
            require(ids.equals(expectedIds), "Class aggregate occurrence IDs do not reconcile");
        }
        require(expected.isEmpty(), "Missing architectural class aggregates");
    }

    private void validatePackageAggregates(Path path, List<EdgeEvidence> edges, List<NodeInfo> nodes) throws IOException {
        Map<String, String> packages = new HashMap<>();
        nodes.forEach(node -> packages.put(node.id(), node.packageLabel()));
        Map<String, Long> expected = new TreeMap<>();
        edges.forEach(edge -> expected.merge(packages.get(edge.source()) + "\u0000"
                + packages.get(edge.target()) + "\u0000" + edge.origin(), 1L, Long::sum));
        List<JsonNode> rows = BaselineJson.readJsonLines(path);
        require(rows.size() == expected.size(), "Architectural package aggregate row count mismatch");
        for (JsonNode row : rows) {
            String key = row.path("caller_package").asText() + "\u0000"
                    + row.path("coupled_package").asText() + "\u0000" + row.path("edge_origin").asText();
            Long count = expected.remove(key);
            require(count != null && count == row.path("invocation_count").asLong(-1),
                    "Architectural package aggregate does not reconcile");
        }
        require(expected.isEmpty(), "Missing architectural package aggregates");
    }

    private List<ExternalCall> readExternalCalls(java.util.Collection<MethodEdgeRow> methodRows) {
        List<ExternalCall> result = new ArrayList<>();
        for (MethodEdgeRow row : methodRows) {
            if (!"RESOLVED_EXTERNAL".equals(row.resolutionStatus())) continue;
            result.add(new ExternalCall(row.callerTypeId(), row.targetTypeDescriptor(), row.id()));
        }
        result.sort(java.util.Comparator.comparing(ExternalCall::edgeId));
        return result;
    }

    private record MethodRow(
            String id, String ownerTypeId, String fileId, String filePath, boolean implicit,
            JsonNode declarationSpan, String exactSourceSlice) {}

    private record MethodEdgeRow(
            String id, String callerTypeId, String callerMethodId, String invocationSiteId,
            String resolutionStatus, String targetTypeId, String targetMethodId,
            String targetTypeDescriptor) {}

    private record ReceiverEdgeRow(
            String id, String callerTypeId, String receiverTypeId, String callerExecutableId,
            String invocationSiteId, String reason, JsonNode receiverProvenance) {}

    private String subjectCommit(Path root) {
        for (Path segment : root) {
            if (COMMIT.matcher(segment.toString()).matches()) return segment.toString();
        }
        return "NOT_REPRESENTED_BY_PROJECTION_PATH";
    }

    private String portableRoot(Path input) {
        return input.toString().replace('\\', '/');
    }

    private String requiredText(JsonNode row, String field, String label) {
        String value = row.path(field).asText();
        require(!value.isBlank(), "Missing " + field + " in " + label);
        return value;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
