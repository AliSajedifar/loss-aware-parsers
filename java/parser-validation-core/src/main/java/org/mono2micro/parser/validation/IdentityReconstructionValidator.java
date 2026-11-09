package org.mono2micro.parser.validation;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.identity.IdentityKeyBuilders;
import org.mono2micro.parser.identity.IdentityKind;
import org.mono2micro.parser.identity.IdentityService;
import org.mono2micro.parser.identity.SemanticKey;
import org.mono2micro.parser.representation.AnnotationFactRecord;
import org.mono2micro.parser.representation.CommentFactRecord;
import org.mono2micro.parser.representation.EntityRecord;
import org.mono2micro.parser.representation.ExecutableRecord;
import org.mono2micro.parser.representation.FieldRecord;
import org.mono2micro.parser.representation.InvocationSiteRecord;
import org.mono2micro.parser.representation.JavaStaticSemanticsExtension;
import org.mono2micro.parser.representation.JavaTypeRecord;
import org.mono2micro.parser.representation.RelationRecord;
import org.mono2micro.parser.representation.RepresentationBundle;

/** Recomputes base-record semantic keys exclusively from their non-identity payload. */
final class IdentityReconstructionValidator {
    private static final String JAVA_NAMESPACE = "org.mono2micro.java.staticsemantics";
    private static final IdentityService IDENTITIES = new IdentityService();

    private IdentityReconstructionValidator() { }

    static List<String> validate(RepresentationBundle bundle) {
        try {
            return validateUnchecked(bundle);
        } catch (RuntimeException failure) {
            return List.of("Typed identity reconstruction failed closed: "
                    + failure.getClass().getSimpleName());
        }
    }

    private static List<String> validateUnchecked(RepresentationBundle bundle) {
        List<String> errors = new ArrayList<>();
        Map<String, String> keys = new HashMap<>();
        bundle.repositorySnapshots().forEach(record -> remember(keys, record.id(), check(
                "RepositorySnapshot", record.id(), record.semanticKey(), IdentityKeyBuilders.snapshot(
                        record.repositoryKey(), record.revision(), record.submoduleStateHash(),
                        record.contentManifestHash()), errors)));
        bundle.buildUnits().forEach(record -> remember(keys, record.id(), check(
                "BuildUnit", record.id(), record.semanticKey(), IdentityKeyBuilders.buildUnit(
                        record.repositorySnapshotId(), record.buildSystem(), record.modulePath()), errors)));
        bundle.sourceRoots().forEach(record -> remember(keys, record.id(), check(
                "SourceRoot", record.id(), record.semanticKey(), IdentityKeyBuilders.sourceRoot(
                        record.buildUnitId(), record.path(), record.sourceSetRole(), record.origin()), errors)));
        bundle.scopeDecisions().forEach(record -> remember(keys, record.id(), check(
                "ScopeDecision", record.id(), record.semanticKey(), IdentityKeyBuilders.scopeDecision(
                        record.subjectId(), bundle.analysis().scopeManifestHash(), record.inclusionState()), errors)));
        bundle.sourceFiles().forEach(record -> remember(keys, record.id(), check(
                "SourceFile", record.id(), record.semanticKey(), IdentityKeyBuilders.sourceFile(
                        record.sourceRootId(), record.path()), errors)));

        TypedEntities entities = new TypedEntities(bundle, keys, errors);
        bundle.entities().forEach(record -> entities.key(record.id()));

        ordinalGroups("AnnotationFact", bundle.annotationFacts(), record -> record.fileId() + '\u0000'
                        + record.targetId() + '\u0000' + record.span().startUtf8Byte() + '\u0000'
                        + record.span().endUtf8Byte(),
                (record, ordinal) -> IdentityKeyBuilders.annotationFact(
                        keys.get(record.fileId()), keys.get(record.targetId()),
                        record.span().startUtf8Byte(), record.span().endUtf8Byte(), ordinal),
                AnnotationFactRecord::id, AnnotationFactRecord::semanticKey, errors);
        bundle.lexicalFacts().forEach(record -> check("LexicalFact", record.id(), record.semanticKey(),
                IdentityKeyBuilders.lexicalFact(keys.get(record.fileId()), keys.get(record.targetId()),
                        record.identifierRole(), record.span().startUtf8Byte(),
                        record.span().endUtf8Byte()), errors));
        ordinalGroups("CommentFact", bundle.commentFacts(), record -> record.fileId() + '\u0000'
                        + record.span().startUtf8Byte() + '\u0000' + record.span().endUtf8Byte(),
                (record, ordinal) -> IdentityKeyBuilders.commentFact(keys.get(record.fileId()),
                        record.span().startUtf8Byte(), record.span().endUtf8Byte(), ordinal),
                CommentFactRecord::id, CommentFactRecord::semanticKey, errors);

        Map<String, Integer> relationOrdinals = bundle.relations().stream()
                .filter(record -> record.siteId() != null)
                .collect(Collectors.toMap(RelationRecord::siteId, RelationRecord::occurrenceIndex,
                        (first, duplicate) -> first));
        siteGroups(bundle.invocationSites(), record -> record.fileId() + '\u0000'
                        + record.span().startUtf8Byte() + '\u0000' + record.span().endUtf8Byte()
                        + '\u0000' + record.kind(), InvocationSiteRecord::lexicalDescriptor,
                InvocationSiteRecord::callerId, InvocationSiteRecord::id,
                InvocationSiteRecord::semanticKey,
                (record, ordinal) -> IdentityKeyBuilders.sourceSite(keys.get(record.fileId()),
                        keys.get(record.callerId()), record.kind(), record.span().startUtf8Byte(),
                        record.span().endUtf8Byte(), relationOrdinals.getOrDefault(record.id(), ordinal)),
                errors);
        bundle.relations().forEach(record -> check("Relation", record.id(), record.semanticKey(),
                relationKey(record), errors));
        return List.copyOf(errors);
    }

    static List<String> validate(JsonNode bundle) {
        try {
            return validateUnchecked(bundle);
        } catch (RuntimeException failure) {
            return List.of("JSON identity reconstruction failed closed: "
                    + failure.getClass().getSimpleName());
        }
    }

    private static List<String> validateUnchecked(JsonNode bundle) {
        List<String> errors = new ArrayList<>();
        Map<String, String> keys = new HashMap<>();
        for (JsonNode record : bundle.path("repository_snapshots")) remember(keys, text(record, "id"), check(
                "RepositorySnapshot", text(record, "id"), text(record, "semantic_key"),
                IdentityKeyBuilders.snapshot(text(record, "repository_key"), text(record, "revision"),
                        text(record, "submodule_state_hash"), text(record, "content_manifest_hash")), errors));
        for (JsonNode record : bundle.path("build_units")) remember(keys, text(record, "id"), check(
                "BuildUnit", text(record, "id"), text(record, "semantic_key"),
                IdentityKeyBuilders.buildUnit(text(record, "repository_snapshot_id"),
                        text(record, "build_system"), text(record, "module_path")), errors));
        for (JsonNode record : bundle.path("source_roots")) remember(keys, text(record, "id"), check(
                "SourceRoot", text(record, "id"), text(record, "semantic_key"),
                IdentityKeyBuilders.sourceRoot(text(record, "build_unit_id"), text(record, "path"),
                        text(record, "source_set_role"), text(record, "origin")), errors));
        String manifest = bundle.path("analysis").path("scope_manifest_hash").asText();
        for (JsonNode record : bundle.path("scope_decisions")) remember(keys, text(record, "id"), check(
                "ScopeDecision", text(record, "id"), text(record, "semantic_key"),
                IdentityKeyBuilders.scopeDecision(text(record, "subject_id"), manifest,
                        text(record, "inclusion_state")), errors));
        for (JsonNode record : bundle.path("source_files")) remember(keys, text(record, "id"), check(
                "SourceFile", text(record, "id"), text(record, "semantic_key"),
                IdentityKeyBuilders.sourceFile(text(record, "source_root_id"),
                        text(record, "path")), errors));

        JsonEntities entities = new JsonEntities(bundle, keys, errors);
        for (JsonNode record : bundle.path("entities")) entities.key(text(record, "id"));

        List<JsonNode> annotations = values(bundle.path("annotation_facts"));
        ordinalGroups("AnnotationFact", annotations, record -> text(record, "file_id") + '\u0000'
                        + text(record, "target_id") + '\u0000' + start(record) + '\u0000' + end(record),
                (record, ordinal) -> IdentityKeyBuilders.annotationFact(keys.get(text(record, "file_id")),
                        keys.get(text(record, "target_id")), start(record), end(record), ordinal),
                record -> text(record, "id"), record -> text(record, "semantic_key"), errors);
        for (JsonNode record : bundle.path("lexical_facts")) check("LexicalFact", text(record, "id"),
                text(record, "semantic_key"), IdentityKeyBuilders.lexicalFact(
                        keys.get(text(record, "file_id")), keys.get(text(record, "target_id")),
                        text(record, "identifier_role"), start(record), end(record)), errors);
        List<JsonNode> comments = values(bundle.path("comment_facts"));
        ordinalGroups("CommentFact", comments, record -> text(record, "file_id") + '\u0000'
                        + start(record) + '\u0000' + end(record),
                (record, ordinal) -> IdentityKeyBuilders.commentFact(keys.get(text(record, "file_id")),
                        start(record), end(record), ordinal), record -> text(record, "id"),
                record -> text(record, "semantic_key"), errors);

        Map<String, Integer> relationOrdinals = new HashMap<>();
        for (JsonNode relation : bundle.path("relations")) if (relation.has("site_id"))
            relationOrdinals.putIfAbsent(text(relation, "site_id"),
                    relation.path("occurrence_index").asInt());
        List<JsonNode> sites = values(bundle.path("invocation_sites"));
        siteGroups(sites, record -> text(record, "file_id") + '\u0000' + start(record) + '\u0000'
                        + end(record) + '\u0000' + text(record, "kind"),
                record -> text(record, "lexical_descriptor"), record -> text(record, "caller_id"),
                record -> text(record, "id"), record -> text(record, "semantic_key"),
                (record, ordinal) -> IdentityKeyBuilders.sourceSite(keys.get(text(record, "file_id")),
                        keys.get(text(record, "caller_id")), text(record, "kind"), start(record),
                        end(record), relationOrdinals.getOrDefault(text(record, "id"), ordinal)), errors);
        for (JsonNode record : bundle.path("relations")) check("Relation", text(record, "id"),
                text(record, "semantic_key"), relationKey(record), errors);
        return List.copyOf(errors);
    }

    private static final class TypedEntities {
        private final Map<String, EntityRecord> entities;
        private final Map<String, JavaTypeRecord> types;
        private final Map<String, ExecutableRecord> executables;
        private final Map<String, FieldRecord> fields;
        private final Map<String, Integer> typeOrdinals;
        private final Map<String, String> keys;
        private final List<String> errors;
        private final Set<String> visiting = new HashSet<>();

        TypedEntities(RepresentationBundle bundle, Map<String, String> keys, List<String> errors) {
            this.entities = bundle.entities().stream().collect(Collectors.toMap(EntityRecord::id,
                    Function.identity(), (first, duplicate) -> first));
            this.types = bundle.javaTypes().stream().collect(Collectors.toMap(JavaTypeRecord::entityId,
                    Function.identity(), (first, duplicate) -> first));
            this.executables = bundle.executables().stream().collect(Collectors.toMap(
                    ExecutableRecord::entityId, Function.identity(), (first, duplicate) -> first));
            this.fields = bundle.fields().stream().collect(Collectors.toMap(FieldRecord::entityId,
                    Function.identity(), (first, duplicate) -> first));
            this.typeOrdinals = new HashMap<>();
            bundle.extensions().stream().filter(extension -> JAVA_NAMESPACE.equals(extension.namespace()))
                    .forEach(extension -> {
                        Object declarations = extension.payload().get("declarations");
                        if (declarations instanceof List<?> values) for (Object value : values) {
                            if (value instanceof JavaStaticSemanticsExtension.DeclarationFact fact
                                    && "TYPE_DETAIL".equals(fact.kind()) && fact.baseEntityId() != null)
                                typeOrdinals.putIfAbsent(fact.baseEntityId(), fact.sourceOrderOrdinal());
                        }
                    });
            bundle.entities().stream().filter(entity -> {
                JavaTypeRecord type = types.get(entity.id());
                return type != null && Set.of("LOCAL", "ANONYMOUS").contains(type.nestingKind());
            }).collect(Collectors.groupingBy(EntityRecord::ownerId)).values().forEach(group -> {
                List<EntityRecord> ordered = group.stream().sorted(Comparator
                        .comparingLong((EntityRecord entity) -> entity.span().startUtf8Byte())
                        .thenComparing(EntityRecord::id)).toList();
                for (int ordinal = 0; ordinal < ordered.size(); ordinal++)
                    typeOrdinals.putIfAbsent(ordered.get(ordinal).id(), ordinal);
            });
            this.keys = keys;
            this.errors = errors;
        }

        String key(String id) {
            if (id == null) return null;
            if (keys.containsKey(id)) return keys.get(id);
            EntityRecord entity = entities.get(id);
            if (entity == null || !visiting.add(id)) {
                errors.add("Entity semantic key dependencies are not reconstructable: " + id);
                return null;
            }
            try {
                SemanticKey expected = switch (entity.kind()) {
                    case "EXECUTABLE" -> executable(entity);
                    case "FIELD" -> field(entity);
                    case "TYPE" -> type(entity);
                    default -> throw new IllegalArgumentException("unknown entity kind");
                };
                String result = check("Entity", entity.id(), entity.semanticKey(), expected, errors);
                remember(keys, entity.id(), result);
                return result;
            } catch (RuntimeException failure) {
                errors.add("Entity semantic key is not reconstructable: " + entity.id());
                return null;
            } finally {
                visiting.remove(id);
            }
        }

        private SemanticKey executable(EntityRecord entity) {
            ExecutableRecord detail = required(executables.get(entity.id()));
            return IdentityKeyBuilders.executable(required(key(detail.ownerTypeId())), entity.name(),
                    detail.sourceParameterTypes(), detail.typeParameterCount(), detail.varargs());
        }

        private SemanticKey field(EntityRecord entity) {
            FieldRecord detail = required(fields.get(entity.id()));
            return IdentityKeyBuilders.field(required(key(detail.ownerTypeId())), entity.name());
        }

        private SemanticKey type(EntityRecord entity) {
            JavaTypeRecord detail = required(types.get(entity.id()));
            if (Set.of("LOCAL", "ANONYMOUS").contains(detail.nestingKind())) {
                return IdentityKeyBuilders.localType(required(key(entity.ownerId())),
                        detail.declarationKind(), required(entity.span()).startUtf8Byte(),
                        required(typeOrdinals.get(entity.id())),
                        "ANONYMOUS".equals(detail.nestingKind()) ? null : entity.name());
            }
            return IdentityKeyBuilders.type(required(keys.get(entity.fileId())), packageName(entity),
                    entity.ownerId() == null ? "" : required(key(entity.ownerId())),
                    detail.declarationKind(), entity.name());
        }

        private String packageName(EntityRecord entity) {
            EntityRecord top = entity;
            while (top.ownerId() != null) {
                EntityRecord owner = entities.get(top.ownerId());
                if (owner == null || !"TYPE".equals(owner.kind()) || owner.qualifiedName() == null) break;
                top = owner;
            }
            return packagePrefix(top.qualifiedName(), top.name());
        }
    }

    private static final class JsonEntities {
        private final Map<String, JsonNode> entities;
        private final Map<String, JsonNode> types;
        private final Map<String, JsonNode> executables;
        private final Map<String, JsonNode> fields;
        private final Map<String, Integer> typeOrdinals = new HashMap<>();
        private final Map<String, String> keys;
        private final List<String> errors;
        private final Set<String> visiting = new HashSet<>();

        JsonEntities(JsonNode bundle, Map<String, String> keys, List<String> errors) {
            entities = indexed(bundle.path("entities"), "id");
            types = indexed(bundle.path("java_types"), "entity_id");
            executables = indexed(bundle.path("executables"), "entity_id");
            fields = indexed(bundle.path("fields"), "entity_id");
            for (JsonNode extension : bundle.path("extensions")) {
                if (!JAVA_NAMESPACE.equals(text(extension, "namespace"))) continue;
                for (JsonNode fact : extension.path("payload").path("declarations"))
                    if ("TYPE_DETAIL".equals(text(fact, "kind")) && fact.has("base_entity_id"))
                        typeOrdinals.putIfAbsent(text(fact, "base_entity_id"),
                                fact.path("source_order_ordinal").asInt());
            }
            entities.values().stream().filter(entity -> {
                JsonNode type = types.get(text(entity, "id"));
                return type != null && Set.of("LOCAL", "ANONYMOUS")
                        .contains(text(type, "nesting_kind"));
            }).collect(Collectors.groupingBy(entity -> text(entity, "owner_id"))).values()
                    .forEach(group -> {
                        List<JsonNode> ordered = group.stream().sorted(Comparator
                                .comparingLong(IdentityReconstructionValidator::start)
                                .thenComparing(entity -> text(entity, "id"))).toList();
                        for (int ordinal = 0; ordinal < ordered.size(); ordinal++)
                            typeOrdinals.putIfAbsent(text(ordered.get(ordinal), "id"), ordinal);
                    });
            this.keys = keys;
            this.errors = errors;
        }

        String key(String id) {
            if (id == null || id.isBlank()) return null;
            if (keys.containsKey(id)) return keys.get(id);
            JsonNode entity = entities.get(id);
            if (entity == null || !visiting.add(id)) {
                errors.add("Entity semantic key dependencies are not reconstructable: " + id);
                return null;
            }
            try {
                SemanticKey expected = switch (text(entity, "kind")) {
                    case "EXECUTABLE" -> executable(entity);
                    case "FIELD" -> field(entity);
                    case "TYPE" -> type(entity);
                    default -> throw new IllegalArgumentException("unknown entity kind");
                };
                String result = check("Entity", id, text(entity, "semantic_key"), expected, errors);
                remember(keys, id, result);
                return result;
            } catch (RuntimeException failure) {
                errors.add("Entity semantic key is not reconstructable: " + id);
                return null;
            } finally {
                visiting.remove(id);
            }
        }

        private SemanticKey executable(JsonNode entity) {
            JsonNode detail = required(executables.get(text(entity, "id")));
            List<String> parameters = new ArrayList<>();
            detail.path("source_parameter_types").forEach(value -> parameters.add(value.asText()));
            return IdentityKeyBuilders.executable(required(key(text(detail, "owner_type_id"))),
                    text(entity, "name"), parameters, detail.path("type_parameter_count").asInt(),
                    detail.path("varargs").asBoolean());
        }

        private SemanticKey field(JsonNode entity) {
            JsonNode detail = required(fields.get(text(entity, "id")));
            return IdentityKeyBuilders.field(required(key(text(detail, "owner_type_id"))),
                    text(entity, "name"));
        }

        private SemanticKey type(JsonNode entity) {
            JsonNode detail = required(types.get(text(entity, "id")));
            if (Set.of("LOCAL", "ANONYMOUS").contains(text(detail, "nesting_kind"))) {
                return IdentityKeyBuilders.localType(required(key(text(entity, "owner_id"))),
                        text(detail, "declaration_kind"), start(entity),
                        required(typeOrdinals.get(text(entity, "id"))),
                        "ANONYMOUS".equals(text(detail, "nesting_kind"))
                                ? null : text(entity, "name"));
            }
            return IdentityKeyBuilders.type(required(keys.get(text(entity, "file_id"))),
                    packageName(entity), entity.has("owner_id")
                            ? required(key(text(entity, "owner_id"))) : "",
                    text(detail, "declaration_kind"), text(entity, "name"));
        }

        private String packageName(JsonNode entity) {
            JsonNode top = entity;
            while (top.has("owner_id")) {
                JsonNode owner = entities.get(text(top, "owner_id"));
                if (owner == null || !"TYPE".equals(text(owner, "kind"))
                        || !owner.has("qualified_name")) break;
                top = owner;
            }
            return packagePrefix(text(top, "qualified_name"), text(top, "name"));
        }
    }

    private static SemanticKey relationKey(RelationRecord record) {
        Map<String, String> ingredients = new HashMap<>();
        ingredients.put("kind", record.kind());
        ingredients.put("source", record.sourceId());
        if (record.siteId() != null) ingredients.put("site", record.siteId());
        ingredients.put("target", targetDescriptor(record.targetReference()));
        return SemanticKey.of(IdentityKind.RELATION, ingredients);
    }

    private static SemanticKey relationKey(JsonNode record) {
        Map<String, String> ingredients = new HashMap<>();
        ingredients.put("kind", text(record, "kind"));
        ingredients.put("source", text(record, "source_id"));
        if (record.has("site_id")) ingredients.put("site", text(record, "site_id"));
        ingredients.put("target", targetDescriptor(record.path("target_reference")));
        return SemanticKey.of(IdentityKind.RELATION, ingredients);
    }

    private static String targetDescriptor(SymbolReference target) {
        return switch (target) {
            case SymbolReference.Local local -> local.stableId();
            case SymbolReference.ProjectExcluded excluded -> excluded.stableId();
            case SymbolReference.External external -> external.descriptor();
            case SymbolReference.Unresolved unresolved -> unresolved.descriptor();
            case SymbolReference.Candidates candidates -> candidates.descriptor();
        };
    }

    private static String targetDescriptor(JsonNode target) {
        return switch (text(target, "reference_kind")) {
            case "LOCAL", "PROJECT_EXCLUDED" -> text(target, "stable_id");
            case "EXTERNAL", "UNRESOLVED", "CANDIDATES" -> text(target, "descriptor");
            default -> throw new IllegalArgumentException("unknown reference kind");
        };
    }

    private static <T> void ordinalGroups(String label, List<T> values, Function<T, String> groupKey,
                                           BiFunction<T, Integer, SemanticKey> expected,
                                           Function<T, String> id, Function<T, String> key,
                                           List<String> errors) {
        values.stream().collect(Collectors.groupingBy(groupKey)).values().forEach(group -> {
            Set<String> actual = group.stream().map(value -> pair(key.apply(value), id.apply(value)))
                    .collect(Collectors.toSet());
            Set<String> recomputed = new HashSet<>();
            for (int ordinal = 0; ordinal < group.size(); ordinal++) {
                SemanticKey semantic = expected.apply(group.getFirst(), ordinal);
                recomputed.add(pair(semantic.canonicalString(), IDENTITIES.idFor(semantic).value()));
            }
            if (!actual.equals(recomputed)) group.forEach(value -> errors.add(
                    label + " semantic key is not reconstructable: " + id.apply(value)));
        });
    }

    private static <T> void siteGroups(List<T> values, Function<T, String> groupKey,
                                       Function<T, String> descriptor, Function<T, String> caller,
                                       Function<T, String> id, Function<T, String> key,
                                       BiFunction<T, Integer, SemanticKey> expected, List<String> errors) {
        values.stream().collect(Collectors.groupingBy(groupKey)).values().forEach(group -> {
            List<T> ordered = group.stream().sorted(Comparator.comparing(descriptor)
                    .thenComparing(caller).thenComparing(id)).toList();
            for (int ordinal = 0; ordinal < ordered.size(); ordinal++) {
                T value = ordered.get(ordinal);
                check("InvocationSite", id.apply(value), key.apply(value),
                        expected.apply(value, ordinal), errors);
            }
        });
    }

    private static String check(String label, String id, String actualKey,
                                SemanticKey expected, List<String> errors) {
        if (expected == null) {
            errors.add(label + " semantic key is not reconstructable: " + id);
            return null;
        }
        String expectedKey = expected.canonicalString();
        if (!expectedKey.equals(actualKey))
            errors.add(label + " semantic key is not reconstructable: " + id);
        if (!IDENTITIES.idFor(expected).value().equals(id))
            errors.add(label + " ID prefix/digest is not reconstructable: " + id);
        return expectedKey;
    }

    private static void remember(Map<String, String> keys, String id, String key) {
        if (id != null && key != null) keys.putIfAbsent(id, key);
    }

    private static String packagePrefix(String qualifiedName, String simpleName) {
        if (qualifiedName == null || qualifiedName.isBlank() || qualifiedName.equals(simpleName)) return "";
        String suffix = "." + simpleName;
        if (!qualifiedName.endsWith(suffix)) throw new IllegalArgumentException("qualified name differs");
        return qualifiedName.substring(0, qualifiedName.length() - suffix.length());
    }

    private static String pair(String key, String id) { return key + '\u0000' + id; }
    private static String text(JsonNode node, String field) { return node.path(field).asText(); }
    private static long start(JsonNode record) { return record.path("span").path("start_utf8_byte").asLong(); }
    private static long end(JsonNode record) { return record.path("span").path("end_utf8_byte").asLong(); }
    private static List<JsonNode> values(JsonNode array) {
        List<JsonNode> result = new ArrayList<>();
        array.forEach(result::add);
        return List.copyOf(result);
    }
    private static Map<String, JsonNode> indexed(JsonNode array, String field) {
        Map<String, JsonNode> result = new HashMap<>();
        array.forEach(value -> result.putIfAbsent(text(value, field), value));
        return result;
    }
    private static <T> T required(T value) {
        if (value == null) throw new IllegalArgumentException("required identity ingredient is absent");
        return value;
    }
}
