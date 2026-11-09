package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.jsparser.common.Hashing;
import org.jsparser.identity.Keys;

/** Optional exact-tree custody boundary. Large configuration/lock data is verified, never parsed as JS. */
final class FrozenCustody {
    final ObjectNode manifest;final Map<String,JsonNode> entries=new TreeMap<>();
    FrozenCustody(JsonNode descriptor,String revision,SortedMap<String,byte[]> inputs)throws Exception {
        Json.keys(descriptor,"manifest_path","raw_root","sha256");
        Path path=Path.of(Json.str(descriptor,"manifest_path"));
        if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)||Files.size(path)>ResourceLimits.frozenManifest()||!Hashing.sha256HexOfFile(path).equals(Json.str(descriptor,"sha256")))throw new IllegalArgumentException("FROZEN_MANIFEST_BINDING");
        manifest=(ObjectNode)Json.read(path,ResourceLimits.frozenManifest());
        if(!manifest.path("commit").asText().equals(revision)||!manifest.path("case_collisions").isEmpty())throw new IllegalArgumentException("FROZEN_REVISION_OR_CASE");
        Path raw=Path.of(Json.str(descriptor,"raw_root")).toRealPath();Set<String> selected=new TreeSet<>();Set<String> folded=new HashSet<>();
        for(JsonNode e:manifest.path("entries")) {
            String p=ProjectInventory.safe(Json.str(e,"path"));if(entries.put(p,e)!=null||!folded.add(p.toLowerCase(Locale.ROOT)))throw new IllegalArgumentException("FROZEN_DUPLICATE_PATH");
            if(e.path("mandatory_bytes").asBoolean()) {
                Path file=WorkerSession.regular(raw,p);
                if(!e.path("custody").asText().equals("RAW_BYTES_VERIFIED")||Files.size(file)!=e.path("size").asLong()||!Hashing.sha256HexOfFile(file).equals(e.path("sha256").asText()))throw new IllegalArgumentException("FROZEN_RAW_BINDING:"+p);
                if(e.path("lfs_pointer").asBoolean()||e.path("mode").asText().equals("120000"))throw new IllegalArgumentException("FROZEN_REQUIRED_INDIRECTION:"+p);
            }
            if(e.path("semantic_input").asBoolean()) {
                selected.add(p);byte[] b=inputs.get(p);
                if(b==null||!Hashing.sha256Hex(b).equals(e.path("sha256").asText()))throw new IllegalArgumentException("FROZEN_INPUT_MISSING_OR_CHANGED:"+p);
            }
            if(e.path("disposition").asText().equals("REQUIRED_NATIVE_SOURCE")&&!e.path("semantic_input").asBoolean())throw new IllegalArgumentException("FROZEN_REQUIRED_SOURCE_OMITTED:"+p);
        }
        if(!inputs.keySet().equals(selected))throw new IllegalArgumentException("FROZEN_INPUT_SET");
        if(!manifest.path("submodules").isEmpty())throw new IllegalArgumentException("FROZEN_SUBMODULE_UNMATERIALIZED");
    }
    boolean configuration(String path){return entries.get(path).path("disposition").asText().equals("CONFIGURATION_OR_LOCK_DATA");}
    JsonNode submodules(){return manifest.path("submodules");}
    String submoduleHash(){return Keys.hash(submodules());}
}
