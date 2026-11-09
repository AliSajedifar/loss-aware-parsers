package org.jsparser.identity;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.jsparser.Json;
import org.jsparser.common.Hashing;

/** RC1 identity engine. Call sites supply the named registry ingredients. */
public final class Keys {
    private final IdentityService service = new IdentityService();
    public ObjectNode record(String prefix, Object... pairs) {
        Map<String,String> ingredients = new TreeMap<>();
        for (int i=0;i<pairs.length;i+=2) ingredients.put((String)pairs[i], (String)pairs[i+1]);
        IdentityKind kind=Arrays.stream(IdentityKind.values()).filter(k->k.prefix().equals(prefix)).findFirst().orElseThrow();
        SemanticKey key=new SemanticKey("javascript-id-v1-rc1",kind,ingredients);
        return Json.obj("id",service.idFor(key).value(),"semantic_key",key.canonicalString());
    }
    public String id(String prefix,Object... pairs) { return record(prefix,pairs).get("id").asText(); }
    public static String hash(com.fasterxml.jackson.databind.JsonNode n) { return Hashing.sha256Hex(Json.bytes(n)); }
}
