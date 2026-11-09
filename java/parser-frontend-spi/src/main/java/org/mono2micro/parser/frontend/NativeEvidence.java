package org.mono2micro.parser.frontend;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.mono2micro.parser.contract.M2mCanonical;

/**
 * One immutable native-evidence observation. Its reference is content-addressed independently of
 * canonical fact links so an adapter can publish the reference before canonical IDs are allocated.
 * Raw evidence remains unchanged; explicitly declared operational locations are replaced by stable
 * logical identifiers only in the structured material used to calculate the reference.
 */
public record NativeEvidence(
        String reference,
        NativeEvidenceKind kind,
        String content,
        List<String> canonicalFactIds,
        Map<String, String> attributes) {

    public static final String OPERATIONAL_LOCATION_ATTRIBUTE_PREFIX = "m2m.operational-location.";
    public static final String EXECUTION_EVIDENCE_ATTRIBUTE_PREFIX = "m2m.execution-evidence.";
    public static final String IDENTITY_CONTRACT_VERSION = "m2m-native-evidence-v3";
    public static final String EXECUTION_EVIDENCE_CONTRACT_VERSION = "stage-7-execution-evidence-v1";

    public NativeEvidence {
        Objects.requireNonNull(kind, "kind");
        content = requireText(content, "content");
        canonicalFactIds = Objects.requireNonNull(canonicalFactIds, "canonicalFactIds").stream()
                .map(value -> requireText(value, "canonical fact id")).distinct()
                .sorted(M2mCanonical.utf8Order()).toList();
        TreeMap<String, String> sorted = new TreeMap<>();
        Objects.requireNonNull(attributes, "attributes").forEach((key, value) ->
                sorted.put(requireText(key, "attribute key"), requireText(value, "attribute value")));
        attributes = Map.copyOf(sorted);
        if (!reference(kind, content, attributes).equals(reference))
            throw new IllegalArgumentException("Native evidence reference does not match its content");
    }

    public static NativeEvidence create(NativeEvidenceKind kind, String content,
                                        List<String> canonicalFactIds, Map<String, String> attributes) {
        return new NativeEvidence(reference(kind, content, attributes), kind, content,
                canonicalFactIds, attributes);
    }

    public static String reference(NativeEvidenceKind kind, String content, Map<String, String> attributes) {
        Objects.requireNonNull(kind, "kind");
        TreeMap<String, String> sorted = new TreeMap<>();
        Objects.requireNonNull(attributes, "attributes").forEach((key, value) ->
                sorted.put(requireText(key, "attribute key"), requireText(value, "attribute value")));
        List<LocationAlias> aliases = operationalLocationAliases(sorted);
        boolean hasExecutionEvidence = sorted.keySet().stream().anyMatch(
                NativeEvidence::isExecutionEvidenceAttribute);
        String domain = hasExecutionEvidence ? IDENTITY_CONTRACT_VERSION
                : aliases.isEmpty() ? "m2m-native-evidence-v1" : "m2m-native-evidence-v2";
        return reference(kind, content, sorted, aliases, domain);
    }

    /**
     * Replays an explicitly versioned identity after raw execution attributes have been moved into
     * a multi-observation sidecar record. Version three is the only contract whose raw attributes
     * are represented separately from semantic attributes.
     */
    public static String reference(NativeEvidenceKind kind, String content,
                                   Map<String, String> semanticAttributes,
                                   String identityContractVersion) {
        Objects.requireNonNull(kind, "kind");
        if (!IDENTITY_CONTRACT_VERSION.equals(identityContractVersion)) {
            throw new IllegalArgumentException("Unsupported explicit native-evidence identity contract: "
                    + identityContractVersion);
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        Objects.requireNonNull(semanticAttributes, "semanticAttributes").forEach((key, value) -> {
            String normalizedKey = requireText(key, "attribute key");
            if (isExecutionEvidenceAttribute(normalizedKey)) {
                throw new IllegalArgumentException("Semantic attributes contain raw execution evidence");
            }
            sorted.put(normalizedKey, requireText(value, "attribute value"));
        });
        return reference(kind, content, sorted, operationalLocationAliases(sorted), identityContractVersion);
    }

    public static Map<String, String> semanticAttributes(Map<String, String> attributes) {
        return selectedAttributes(attributes, false);
    }

    public static Map<String, String> executionAttributes(Map<String, String> attributes) {
        return selectedAttributes(attributes, true);
    }

    private static Map<String, String> selectedAttributes(Map<String, String> attributes, boolean execution) {
        TreeMap<String, String> selected = new TreeMap<>();
        Objects.requireNonNull(attributes, "attributes").forEach((key, value) -> {
            String normalizedKey = requireText(key, "attribute key");
            if (isExecutionEvidenceAttribute(normalizedKey) == execution) {
                selected.put(normalizedKey, requireText(value, "attribute value"));
            }
        });
        return Map.copyOf(selected);
    }

    private static String reference(NativeEvidenceKind kind, String content, Map<String, String> sorted,
                                    List<LocationAlias> aliases, String domain) {
        String addressedContent = aliases.isEmpty() ? requireText(content, "content")
                : addressValue(requireText(content, "content"), aliases);
        Map<String, String> identityAttributes = new TreeMap<>();
        sorted.forEach((key, value) -> {
            if (!isExecutionEvidenceAttribute(key)) identityAttributes.put(key, value);
        });
        Map<String, String> addressedAttributes = aliases.isEmpty() ? identityAttributes
                : addressAttributes(identityAttributes, aliases);
        String body = String.join("|",
                M2mCanonical.segment("kind", kind.name()),
                M2mCanonical.segment("content", addressedContent),
                M2mCanonical.segment("attributes", M2mCanonical.map(addressedAttributes)));
        return "native-evidence:" + M2mCanonical.hash(domain, body);
    }

    public static Map<String, String> withOperationalLocation(Map<String, String> attributes,
                                                               String logicalIdentifier,
                                                               String rawLocation) {
        String key = operationalLocationAttribute(logicalIdentifier);
        String location = requireText(rawLocation, "raw operational location");
        TreeMap<String, String> augmented = new TreeMap<>();
        Objects.requireNonNull(attributes, "attributes").forEach((attributeKey, value) ->
                augmented.put(requireText(attributeKey, "attribute key"),
                        requireText(value, "attribute value")));
        String previous = augmented.putIfAbsent(key, location);
        if (previous != null && !previous.equals(location))
            throw new IllegalArgumentException("Operational location logical identifier is already bound: "
                    + logicalIdentifier);
        return Map.copyOf(augmented);
    }

    public static String operationalLocationAttribute(String logicalIdentifier) {
        String identifier = requireText(logicalIdentifier, "logical operational location identifier");
        if (!identifier.matches("[a-z0-9]+(?:[._-][a-z0-9]+)*"))
            throw new IllegalArgumentException("Invalid logical operational location identifier: " + identifier);
        return OPERATIONAL_LOCATION_ATTRIBUTE_PREFIX + identifier;
    }

    public static boolean isOperationalLocationAttribute(String attributeName) {
        return attributeName != null && attributeName.startsWith(OPERATIONAL_LOCATION_ATTRIBUTE_PREFIX);
    }

    /**
     * Names operational execution metadata retained in the sidecar but excluded from scientific
     * native-evidence content addressing under {@link #IDENTITY_CONTRACT_VERSION}.
     */
    public static String executionEvidenceAttribute(String logicalIdentifier) {
        String identifier = requireText(logicalIdentifier, "execution evidence identifier");
        if (!identifier.matches("[a-z0-9]+(?:[._-][a-z0-9]+)*"))
            throw new IllegalArgumentException("Invalid execution evidence identifier: " + logicalIdentifier);
        return EXECUTION_EVIDENCE_ATTRIBUTE_PREFIX + identifier;
    }

    public static boolean isExecutionEvidenceAttribute(String attributeName) {
        return attributeName != null && attributeName.startsWith(EXECUTION_EVIDENCE_ATTRIBUTE_PREFIX);
    }

    private static List<LocationAlias> operationalLocationAliases(Map<String, String> attributes) {
        TreeMap<String, String> rawToLogical = new TreeMap<>();
        attributes.forEach((key, value) -> {
            if (!isOperationalLocationAttribute(key)) return;
            String logical = key.substring(OPERATIONAL_LOCATION_ATTRIBUTE_PREFIX.length());
            operationalLocationAttribute(logical);
            addAlias(rawToLogical, requireText(value, "raw operational location"), logical);
            if (value.indexOf('\\') >= 0) addAlias(rawToLogical, value.replace('\\', '/'), logical);
            if (value.indexOf('/') >= 0) addAlias(rawToLogical, value.replace('/', '\\'), logical);
        });
        return rawToLogical.entrySet().stream()
                .map(entry -> new LocationAlias(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingInt((LocationAlias alias) -> alias.raw().length()).reversed()
                        .thenComparing(LocationAlias::raw).thenComparing(LocationAlias::logical))
                .toList();
    }

    private static void addAlias(Map<String, String> rawToLogical, String raw, String logical) {
        String previous = rawToLogical.putIfAbsent(raw, logical);
        if (previous != null && !previous.equals(logical))
            throw new IllegalArgumentException("Operational location is bound to multiple logical identifiers");
    }

    private static Map<String, String> addressAttributes(Map<String, String> attributes,
                                                         List<LocationAlias> aliases) {
        TreeMap<String, String> addressed = new TreeMap<>();
        attributes.forEach((key, value) -> {
            String addressedKey = addressValue(key, aliases);
            String previous = addressed.putIfAbsent(addressedKey, addressValue(value, aliases));
            if (previous != null)
                throw new IllegalArgumentException("Operational location normalization collided attribute keys");
        });
        return addressed;
    }

    private static String addressValue(String value, List<LocationAlias> aliases) {
        List<String> segments = new ArrayList<>();
        int cursor = 0;
        while (cursor < value.length()) {
            Match match = nextMatch(value, cursor, aliases);
            if (match == null) break;
            segments.add(M2mCanonical.segment("literal", value.substring(cursor, match.index())));
            segments.add(M2mCanonical.segment("operational-location", match.alias().logical()));
            cursor = match.index() + match.alias().raw().length();
        }
        segments.add(M2mCanonical.segment("literal", value.substring(cursor)));
        return M2mCanonical.list(segments);
    }

    private static Match nextMatch(String value, int from, List<LocationAlias> aliases) {
        Match best = null;
        for (LocationAlias alias : aliases) {
            int index = value.indexOf(alias.raw(), from);
            if (index < 0) continue;
            if (best == null || index < best.index()
                    || index == best.index() && alias.raw().length() > best.alias().raw().length()
                    || index == best.index() && alias.raw().length() == best.alias().raw().length()
                    && alias.logical().compareTo(best.alias().logical()) < 0)
                best = new Match(index, alias);
        }
        return best;
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }

    private record LocationAlias(String raw, String logical) { }

    private record Match(int index, LocationAlias alias) { }
}
