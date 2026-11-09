package org.mono2micro.parser.validation.harness;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/** Canonical signed-payload and public-key fingerprint contract for subject approval v2. */
public final class SubjectAuthorityApprovalV2Codec {
    public static final String CANONICALIZATION =
            "UTF-8 JSON; recursively sorted object keys; compact separators; approval_seal removed";
    private static final ObjectMapper JSON = new ObjectMapper(
            com.fasterxml.jackson.core.JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());

    private SubjectAuthorityApprovalV2Codec() { }

    public static byte[] signedPayload(ObjectNode approval) throws Exception {
        ObjectNode payload = approval.deepCopy();
        payload.remove("approval_seal");
        return canonicalBytes(payload);
    }

    public static byte[] canonicalBytes(JsonNode value) throws Exception {
        return JSON.writeValueAsBytes(sorted(value));
    }

    public static String publicKeyFingerprint(PublicKey publicKey) {
        if (publicKey == null || publicKey.getEncoded() == null) {
            throw new IllegalArgumentException("Encoded public key is required");
        }
        return sha256Hex(publicKey.getEncoded());
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static JsonNode sorted(JsonNode value) {
        if (value.isObject()) {
            ObjectNode result = JSON.createObjectNode();
            List<String> names = new ArrayList<>();
            value.fieldNames().forEachRemaining(names::add);
            names.sort(Comparator.naturalOrder());
            names.forEach(name -> result.set(name, sorted(value.get(name))));
            return result;
        }
        if (value.isArray()) {
            ArrayNode result = JSON.createArrayNode();
            value.forEach(item -> result.add(sorted(item)));
            return result;
        }
        return value.deepCopy();
    }
}
