package org.mono2micro.parser.identity;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.mono2micro.parser.contract.Hashing;

public final class IdentityService {
    private final Map<String, Registered> byId = new HashMap<>();
    private final Map<String, Registered> byKey = new HashMap<>();

    public StableId idFor(SemanticKey key) {
        Objects.requireNonNull(key, "key");
        String hashInput = "identity-scheme=" + key.schemeVersion() + "\n" + key.canonicalString();
        return new StableId(key.kind(), key.kind().prefix() + ':' + Hashing.sha256Hex(hashInput));
    }

    public synchronized StableId register(SemanticKey key, String canonicalFactFingerprint) {
        Objects.requireNonNull(canonicalFactFingerprint, "canonicalFactFingerprint");
        StableId id = idFor(key);
        Registered incoming = new Registered(key.canonicalString(), canonicalFactFingerprint);
        Registered sameKey = byKey.putIfAbsent(key.canonicalString(), incoming);
        if (sameKey != null && !sameKey.factFingerprint.equals(canonicalFactFingerprint)) {
            throw new IdentityConflictException("ID_DUPLICATE_CONFLICT for key " + key.canonicalString());
        }
        Registered sameId = byId.putIfAbsent(id.value(), incoming);
        if (sameId != null && !sameId.semanticKey.equals(key.canonicalString())) {
            throw new IdentityConflictException("ID_COLLISION for digest " + id.value());
        }
        return id;
    }

    private record Registered(String semanticKey, String factFingerprint) {}
}

