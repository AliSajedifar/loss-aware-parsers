package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.serialization.BundleSerializer;

/**
 * Builds receiver-aware decomposition views without changing canonical facts or declared-target truth.
 * Production entry points accept only bytes that pass Schema 2.1 and JSON semantic validation.
 */
public final class ReceiverAwareGraphProjector {
    public static final String DECLARED_CALL = "DECLARED_CALL";
    public static final String RECEIVER_DEPENDENCY = "RECEIVER_DEPENDENCY";
    public static final String RECEIVER_REASON_NON_LOCAL_TARGET =
            "INCLUDED_LOCAL_RECEIVER_WITH_NON_LOCAL_DECLARED_TARGET";
    public static final String RECEIVER_REASON_DIFFERENT_LOCAL_OWNER =
            "INCLUDED_LOCAL_RECEIVER_DIFFERS_FROM_DECLARED_LOCAL_OWNER";
    public static final String FIELD_PROVENANCE_UNAVAILABLE =
            "NO_CANONICAL_INVOCATION_TO_FIELD_LINK";

    public ReceiverAwareProjection project(byte[] canonicalBundleBytes) {
        JsonNode validated = new BundleSerializer().readValidated(canonicalBundleBytes.clone());
        return projectValidated(validated);
    }

    /**
     * Projects from the published canonical bundle file. The parsed bundle and the validation
     * applied to it are the ones the array form produces, without retaining the bytes beside the
     * parsed tree.
     */
    public ReceiverAwareProjection project(java.nio.file.Path canonicalBundle) {
        return projectValidated(new BundleSerializer().readValidated(canonicalBundle));
    }

    ReceiverAwareProjection projectValidated(JsonNode bundle) {
        Index index = Index.of(bundle);
        List<Map<String, Object>> receivers = receiverDependencies(bundle, index);
        List<Map<String, Object>> receiverClasses = aggregateClasses(receivers, RECEIVER_DEPENDENCY);
        List<Map<String, Object>> receiverPackages = aggregatePackages(receiverClasses, RECEIVER_DEPENDENCY);

        List<Map<String, Object>> architectural = declaredLocalDependencies(bundle, index);
        architectural.addAll(receivers.stream().map(this::receiverArchitecturalRow).toList());
        architectural.sort(Comparator.comparing(row -> row.get("edge_id").toString()));
        List<Map<String, Object>> architecturalClasses = aggregateArchitecturalClasses(architectural);
        List<Map<String, Object>> architecturalPackages = aggregateArchitecturalPackages(architecturalClasses);
        return new ReceiverAwareProjection(receivers, receiverClasses, receiverPackages,
                architectural, architecturalClasses, architecturalPackages);
    }

    private List<Map<String, Object>> receiverDependencies(JsonNode bundle, Index index) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode site : bundle.path("invocation_sites")) {
            JsonNode receiver = site.get("receiver_static_type_reference");
            if (!isReference(receiver, "LOCAL")) continue;
            LocalType receiverType = includedLocalType(receiver, index);
            if (receiverType == null || representedByDeclaredLocalTarget(site, receiverType.id(), index)) continue;

            Caller caller = caller(site, index);
            JsonNode resolution = site.path("declared_target");
            String status = requiredText(resolution, "status");
            Map<String, Object> row = new TreeMap<>();
            row.put("caller_executable_id", caller.executableId());
            row.put("caller_package", caller.packageName());
            row.put("caller_type_id", caller.typeId());
            row.put("caller_type_qualified_name", caller.qualifiedName());
            row.put("declared_java_target_reference", copyOrNull(resolution.get("target")));
            row.put("declared_target_descriptor", textOrNull(resolution.get("descriptor")));
            row.put("declared_target_resolution_status", status);
            row.put("edge_id", receiverEdgeId(requiredText(site, "id"), receiverType.id()));
            row.put("edge_origin", RECEIVER_DEPENDENCY);
            row.put("invocation_site_id", requiredText(site, "id"));
            row.put("reason", "RESOLVED_LOCAL".equals(status)
                    ? RECEIVER_REASON_DIFFERENT_LOCAL_OWNER : RECEIVER_REASON_NON_LOCAL_TARGET);
            row.put("receiver_package", receiverType.packageName());
            row.put("receiver_provenance", receiverProvenance(site, receiverType, index));
            row.put("receiver_type_id", receiverType.id());
            row.put("receiver_type_qualified_name", receiverType.qualifiedName());
            row.put("receiver_type_reference", receiver.deepCopy());
            rows.add(row);
        }
        rows.sort(Comparator.comparing(row -> row.get("edge_id").toString()));
        return rows;
    }

    private List<Map<String, Object>> declaredLocalDependencies(JsonNode bundle, Index index) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode site : bundle.path("invocation_sites")) {
            JsonNode resolution = site.path("declared_target");
            if (!"RESOLVED_LOCAL".equals(resolution.path("status").asText())) continue;
            JsonNode target = resolution.get("target");
            if (!isReference(target, "LOCAL"))
                throw new IllegalArgumentException("RESOLVED_LOCAL target is not a local reference");
            JsonNode targetExecutable = index.executables().get(requiredText(target, "stable_id"));
            if (targetExecutable == null)
                throw new IllegalArgumentException("Declared local target executable does not close");
            LocalType targetType = requiredIncludedType(
                    requiredText(targetExecutable, "owner_type_id"), index, "declared local target owner");
            Caller caller = caller(site, index);
            String siteId = requiredText(site, "id");
            Map<String, Object> row = new TreeMap<>();
            row.put("caller_executable_id", caller.executableId());
            row.put("caller_package", caller.packageName());
            row.put("caller_type_id", caller.typeId());
            row.put("caller_type_qualified_name", caller.qualifiedName());
            row.put("coupled_package", targetType.packageName());
            row.put("coupled_type_id", targetType.id());
            row.put("coupled_type_qualified_name", targetType.qualifiedName());
            row.put("declared_java_target_reference", target.deepCopy());
            row.put("declared_target_resolution_status", "RESOLVED_LOCAL");
            row.put("edge_id", architecturalEdgeId(DECLARED_CALL, siteId, targetType.id()));
            row.put("edge_origin", DECLARED_CALL);
            row.put("invocation_site_id", siteId);
            row.put("reason", "RESOLVED_LOCAL_DECLARED_TARGET");
            row.put("source_edge_id", "method-dependency:" + siteId);
            rows.add(row);
        }
        return rows;
    }

    private Map<String, Object> receiverArchitecturalRow(Map<String, Object> receiver) {
        Map<String, Object> row = new TreeMap<>();
        row.put("caller_executable_id", receiver.get("caller_executable_id"));
        row.put("caller_package", receiver.get("caller_package"));
        row.put("caller_type_id", receiver.get("caller_type_id"));
        row.put("caller_type_qualified_name", receiver.get("caller_type_qualified_name"));
        row.put("coupled_package", receiver.get("receiver_package"));
        row.put("coupled_type_id", receiver.get("receiver_type_id"));
        row.put("coupled_type_qualified_name", receiver.get("receiver_type_qualified_name"));
        row.put("declared_java_target_reference", receiver.get("declared_java_target_reference"));
        row.put("declared_target_resolution_status", receiver.get("declared_target_resolution_status"));
        String siteId = receiver.get("invocation_site_id").toString();
        String targetId = receiver.get("receiver_type_id").toString();
        row.put("edge_id", architecturalEdgeId(RECEIVER_DEPENDENCY, siteId, targetId));
        row.put("edge_origin", RECEIVER_DEPENDENCY);
        row.put("invocation_site_id", siteId);
        row.put("reason", receiver.get("reason"));
        row.put("source_edge_id", receiver.get("edge_id"));
        return row;
    }

    private boolean representedByDeclaredLocalTarget(JsonNode site, String receiverTypeId, Index index) {
        JsonNode resolution = site.path("declared_target");
        if (!"RESOLVED_LOCAL".equals(resolution.path("status").asText())) return false;
        JsonNode target = resolution.get("target");
        if (!isReference(target, "LOCAL")) return false;
        JsonNode executable = index.executables().get(target.path("stable_id").asText());
        return executable != null && receiverTypeId.equals(executable.path("owner_type_id").asText());
    }

    private Map<String, Object> receiverProvenance(JsonNode site, LocalType type, Index index) {
        JsonNode entity = index.entities().get(type.id());
        JsonNode file = index.files().get(requiredText(entity, "file_id"));
        JsonNode root = index.roots().get(requiredText(file, "source_root_id"));
        JsonNode unit = index.units().get(requiredText(root, "build_unit_id"));
        Map<String, Object> provenance = new TreeMap<>();
        provenance.put("build_unit_id", requiredText(unit, "id"));
        provenance.put("build_unit_module_path", requiredText(unit, "module_path"));
        provenance.put("evidence_kind", "INVOCATION_RECEIVER_STATIC_TYPE");
        provenance.put("field_provenance_status", FIELD_PROVENANCE_UNAVAILABLE);
        provenance.put("receiver_source_slice", textOrNull(site.get("receiver_source_slice")));
        provenance.put("source_file_id", requiredText(file, "id"));
        provenance.put("source_file_inclusion_state", requiredText(file, "inclusion_state"));
        provenance.put("source_file_path", requiredText(file, "path"));
        provenance.put("source_root_id", requiredText(root, "id"));
        provenance.put("source_root_inclusion_state", requiredText(root, "inclusion_state"));
        provenance.put("type_entity_id", type.id());
        provenance.put("type_entity_inclusion_state", requiredText(entity, "inclusion_state"));
        provenance.put("type_entity_semantic_key", requiredText(entity, "semantic_key"));
        return provenance;
    }

    private LocalType includedLocalType(JsonNode reference, Index index) {
        String typeId = requiredText(reference, "stable_id");
        LocalType type = includedLocalType(typeId, index);
        if (type == null) return null;
        JsonNode entity = index.entities().get(typeId);
        String qualifiedName = entity.path("qualified_name").asText();
        if (!qualifiedName.isBlank() && !qualifiedName.equals(reference.path("descriptor").asText())) return null;
        return type;
    }

    private LocalType includedLocalType(String typeId, Index index) {
        JsonNode entity = index.entities().get(typeId);
        JsonNode javaType = index.types().get(typeId);
        if (entity == null || javaType == null || !"TYPE".equals(entity.path("kind").asText())
                || !"INCLUDED".equals(entity.path("inclusion_state").asText())) return null;
        JsonNode file = index.files().get(entity.path("file_id").asText());
        if (file == null || !"INCLUDED".equals(file.path("inclusion_state").asText())) return null;
        JsonNode root = index.roots().get(file.path("source_root_id").asText());
        if (root == null || !"INCLUDED".equals(root.path("inclusion_state").asText())) return null;
        if (!index.units().containsKey(root.path("build_unit_id").asText())) return null;
        String packageName = index.typePackages().get(typeId);
        String qualifiedName = entity.path("qualified_name").asText();
        if (qualifiedName.isBlank()) {
            if (!"ANONYMOUS".equals(javaType.path("nesting_kind").asText()))
                throw new IllegalArgumentException("qualified_name is required for a named included type");
            qualifiedName = (packageName.isBlank() ? "" : packageName + ".")
                    + "<anonymous@" + typeId + ">";
        }
        return new LocalType(typeId, qualifiedName, packageName);
    }

    private LocalType requiredIncludedType(String id, Index index, String label) {
        LocalType type = includedLocalType(id, index);
        if (type == null) throw new IllegalArgumentException(label + " is not an included local type: " + id);
        return type;
    }

    private Caller caller(JsonNode site, Index index) {
        String executableId = requiredText(site, "caller_id");
        JsonNode executable = index.executables().get(executableId);
        if (executable == null) throw new IllegalArgumentException("Caller executable does not close: " + executableId);
        LocalType type = requiredIncludedType(requiredText(executable, "owner_type_id"), index, "caller owner");
        return new Caller(executableId, type.id(), type.qualifiedName(), type.packageName());
    }

    private List<Map<String, Object>> aggregateClasses(List<Map<String, Object>> occurrences, String origin) {
        Map<String, ClassAggregate> aggregates = new TreeMap<>();
        for (Map<String, Object> row : occurrences) {
            String callerId = row.get("caller_type_id").toString();
            String receiverId = row.get("receiver_type_id").toString();
            String key = callerId + "|" + receiverId;
            aggregates.computeIfAbsent(key, ignored -> new ClassAggregate(origin, callerId,
                    row.get("caller_type_qualified_name").toString(), row.get("caller_package").toString(),
                    receiverId, row.get("receiver_type_qualified_name").toString(),
                    row.get("receiver_package").toString()))
                    .add(row.get("edge_id").toString(), row.get("invocation_site_id").toString(),
                            row.get("caller_executable_id").toString());
        }
        return aggregates.values().stream().map(ClassAggregate::receiverRow).toList();
    }

    private List<Map<String, Object>> aggregatePackages(List<Map<String, Object>> classes, String origin) {
        Map<String, PackageAggregate> aggregates = new TreeMap<>();
        for (Map<String, Object> row : classes) {
            String callerPackage = row.get("caller_package").toString();
            String receiverPackage = row.get("receiver_package").toString();
            String key = callerPackage + "|" + receiverPackage;
            aggregates.computeIfAbsent(key, ignored -> new PackageAggregate(
                    origin, callerPackage, receiverPackage)).addReceiverClass(row);
        }
        return aggregates.values().stream().map(PackageAggregate::receiverRow).toList();
    }

    private List<Map<String, Object>> aggregateArchitecturalClasses(List<Map<String, Object>> occurrences) {
        Map<String, ClassAggregate> aggregates = new TreeMap<>();
        for (Map<String, Object> row : occurrences) {
            String origin = row.get("edge_origin").toString();
            String callerId = row.get("caller_type_id").toString();
            String coupledId = row.get("coupled_type_id").toString();
            String key = origin + "|" + callerId + "|" + coupledId;
            aggregates.computeIfAbsent(key, ignored -> new ClassAggregate(origin, callerId,
                    row.get("caller_type_qualified_name").toString(), row.get("caller_package").toString(),
                    coupledId, row.get("coupled_type_qualified_name").toString(),
                    row.get("coupled_package").toString()))
                    .add(row.get("edge_id").toString(), row.get("invocation_site_id").toString(),
                            row.get("caller_executable_id").toString());
        }
        return aggregates.values().stream().map(ClassAggregate::architecturalRow).toList();
    }

    private List<Map<String, Object>> aggregateArchitecturalPackages(List<Map<String, Object>> classes) {
        Map<String, PackageAggregate> aggregates = new TreeMap<>();
        for (Map<String, Object> row : classes) {
            String origin = row.get("edge_origin").toString();
            String callerPackage = row.get("caller_package").toString();
            String coupledPackage = row.get("coupled_package").toString();
            String key = origin + "|" + callerPackage + "|" + coupledPackage;
            aggregates.computeIfAbsent(key, ignored -> new PackageAggregate(
                    origin, callerPackage, coupledPackage)).addArchitecturalClass(row);
        }
        return aggregates.values().stream().map(PackageAggregate::architecturalRow).toList();
    }

    private String receiverEdgeId(String siteId, String receiverId) {
        return "receiver-dependency:" + hash(siteId + "|" + receiverId);
    }

    private String architecturalEdgeId(String origin, String siteId, String targetId) {
        return "architectural-dependency:" + hash(origin + "|" + siteId + "|" + targetId);
    }

    private static String hash(String value) {
        return Hashing.sha256Hex(value.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isReference(JsonNode reference, String kind) {
        return reference != null && reference.isObject() && kind.equals(reference.path("reference_kind").asText());
    }

    private static Object copyOrNull(JsonNode value) {
        return value == null || value.isNull() || value.isMissingNode() ? null : value.deepCopy();
    }

    private static String textOrNull(JsonNode value) {
        return value == null || value.isNull() || value.isMissingNode() ? null : value.asText();
    }

    private static String requiredText(JsonNode node, String field) {
        String value = node.path(field).asText();
        if (value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }

    private record LocalType(String id, String qualifiedName, String packageName) { }
    private record Caller(String executableId, String typeId, String qualifiedName, String packageName) { }

    private record Index(Map<String, JsonNode> entities, Map<String, JsonNode> types,
                         Map<String, JsonNode> executables, Map<String, JsonNode> files,
                         Map<String, JsonNode> roots, Map<String, JsonNode> units,
                         Map<String, String> typePackages) {
        private static Index of(JsonNode bundle) {
            Map<String, JsonNode> entities = byId(bundle.path("entities"), "id");
            Map<String, JsonNode> types = byId(bundle.path("java_types"), "entity_id");
            return new Index(entities, types, byId(bundle.path("executables"), "entity_id"),
                    byId(bundle.path("source_files"), "id"), byId(bundle.path("source_roots"), "id"),
                    byId(bundle.path("build_units"), "id"), typePackages(entities, types));
        }

        private static Map<String, JsonNode> byId(JsonNode values, String field) {
            Map<String, JsonNode> result = new TreeMap<>();
            for (JsonNode value : values) {
                String id = value.path(field).asText();
                if (id.isBlank() || result.put(id, value) != null)
                    throw new IllegalArgumentException("Missing or duplicate " + field);
            }
            return result;
        }

        private static Map<String, String> typePackages(Map<String, JsonNode> entities,
                                                         Map<String, JsonNode> types) {
            Map<String, String> result = new TreeMap<>();
            for (String id : types.keySet()) packageFor(id, entities, types, result, new HashSet<>());
            return result;
        }

        private static String packageFor(String id, Map<String, JsonNode> entities,
                                         Map<String, JsonNode> types, Map<String, String> memo,
                                         Set<String> visiting) {
            if (memo.containsKey(id)) return memo.get(id);
            if (!visiting.add(id)) throw new IllegalArgumentException("Type owner cycle");
            JsonNode entity = entities.get(id);
            JsonNode type = types.get(id);
            if (entity == null || type == null) throw new IllegalArgumentException("Type does not close: " + id);
            String result;
            if ("TOP_LEVEL".equals(type.path("nesting_kind").asText())) {
                String qualified = requiredText(entity, "qualified_name");
                int separator = qualified.lastIndexOf('.');
                result = separator < 0 ? "" : qualified.substring(0, separator);
            } else {
                String owner = entity.path("owner_id").asText();
                if (!types.containsKey(owner)) {
                    JsonNode ownerEntity = entities.get(owner);
                    owner = ownerEntity == null ? "" : ownerEntity.path("owner_id").asText();
                }
                result = owner.isBlank() ? "" : packageFor(owner, entities, types, memo, visiting);
            }
            visiting.remove(id);
            memo.put(id, result);
            return result;
        }
    }

    private static final class ClassAggregate {
        private final String origin;
        private final String callerId;
        private final String callerName;
        private final String callerPackage;
        private final String targetId;
        private final String targetName;
        private final String targetPackage;
        private final Set<String> occurrenceEdges = new TreeSet<>();
        private final Set<String> sites = new TreeSet<>();
        private final Set<String> callers = new TreeSet<>();

        private ClassAggregate(String origin, String callerId, String callerName, String callerPackage,
                               String targetId, String targetName, String targetPackage) {
            this.origin = origin;
            this.callerId = callerId;
            this.callerName = callerName;
            this.callerPackage = callerPackage;
            this.targetId = targetId;
            this.targetName = targetName;
            this.targetPackage = targetPackage;
        }

        private void add(String edge, String site, String caller) {
            occurrenceEdges.add(edge);
            sites.add(site);
            callers.add(caller);
        }

        private Map<String, Object> receiverRow() {
            Map<String, Object> row = base("receiver-class-dependency:");
            row.put("receiver_package", targetPackage);
            row.put("receiver_type_id", targetId);
            row.put("receiver_type_qualified_name", targetName);
            row.put("receiver_dependency_edge_ids", List.copyOf(occurrenceEdges));
            return row;
        }

        private Map<String, Object> architecturalRow() {
            Map<String, Object> row = base("architectural-class-dependency:");
            row.put("coupled_package", targetPackage);
            row.put("coupled_type_id", targetId);
            row.put("coupled_type_qualified_name", targetName);
            row.put("architectural_occurrence_edge_ids", List.copyOf(occurrenceEdges));
            return row;
        }

        private Map<String, Object> base(String prefix) {
            Map<String, Object> row = new TreeMap<>();
            row.put("caller_executable_ids", List.copyOf(callers));
            row.put("caller_package", callerPackage);
            row.put("caller_type_id", callerId);
            row.put("caller_type_qualified_name", callerName);
            row.put("edge_id", prefix + hash(origin + "|" + callerId + "|" + targetId));
            row.put("edge_origin", origin);
            row.put("invocation_count", sites.size());
            row.put("invocation_site_ids", List.copyOf(sites));
            return row;
        }
    }

    private static final class PackageAggregate {
        private final String origin;
        private final String callerPackage;
        private final String targetPackage;
        private final Set<String> classEdges = new TreeSet<>();
        private final Set<String> sites = new TreeSet<>();
        private final Set<String> occurrences = new TreeSet<>();

        private PackageAggregate(String origin, String callerPackage, String targetPackage) {
            this.origin = origin;
            this.callerPackage = callerPackage;
            this.targetPackage = targetPackage;
        }

        @SuppressWarnings("unchecked")
        private void addReceiverClass(Map<String, Object> row) {
            classEdges.add(row.get("edge_id").toString());
            sites.addAll((List<String>) row.get("invocation_site_ids"));
            occurrences.addAll((List<String>) row.get("receiver_dependency_edge_ids"));
        }

        @SuppressWarnings("unchecked")
        private void addArchitecturalClass(Map<String, Object> row) {
            classEdges.add(row.get("edge_id").toString());
            sites.addAll((List<String>) row.get("invocation_site_ids"));
            occurrences.addAll((List<String>) row.get("architectural_occurrence_edge_ids"));
        }

        private Map<String, Object> receiverRow() {
            Map<String, Object> row = base("receiver-package-dependency:");
            row.put("receiver_class_edge_ids", List.copyOf(classEdges));
            row.put("receiver_dependency_edge_ids", List.copyOf(occurrences));
            row.put("receiver_package", targetPackage);
            return row;
        }

        private Map<String, Object> architecturalRow() {
            Map<String, Object> row = base("architectural-package-dependency:");
            row.put("architectural_class_edge_ids", List.copyOf(classEdges));
            row.put("architectural_occurrence_edge_ids", List.copyOf(occurrences));
            row.put("coupled_package", targetPackage);
            return row;
        }

        private Map<String, Object> base(String prefix) {
            Map<String, Object> row = new TreeMap<>();
            row.put("caller_package", callerPackage);
            row.put("edge_id", prefix + hash(origin + "|" + callerPackage + "|" + targetPackage));
            row.put("edge_origin", origin);
            row.put("invocation_count", sites.size());
            row.put("invocation_site_ids", List.copyOf(sites));
            return row;
        }
    }
}
