package org.jsparser;

import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.jsparser.common.Hashing;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class R14CustodyTest {
    @Test void corpusSwitchBindingsStayLocalAndNestedClosuresCaptureTheCaseBinding()throws Exception {
        String source="const index=7; export function reduce(action){ switch(index){ case 0: const index=1; const f=()=>index; return [index,f]; } return index; }";
        ObjectNode b=R4CoreTest.analyze(R4CoreTest.input("switch.js",source)).bundle();R4CoreTest.validate(b);var p=R4CoreTest.payload(b,"switch.js");
        var inner=R4CoreTest.reference(p,source.indexOf("()=>index")+4,source.indexOf("()=>index")+9);var outside=R4CoreTest.reference(p,source.lastIndexOf("index"),source.lastIndexOf("index")+5);
        assertEquals("RESOLVED_LOCAL",inner.path("resolution").path("status").asText());assertEquals("RESOLVED_LOCAL",outside.path("resolution").path("status").asText());assertNotEquals(inner.path("resolution").path("target"),outside.path("resolution").path("target"));
        var discriminant=R4CoreTest.reference(p,source.indexOf("switch(index")+7,source.indexOf("switch(index")+12);assertEquals(outside.path("resolution").path("target"),discriminant.path("resolution").path("target"));
        String target=inner.path("resolution").path("target").path("stable_id").asText();String scope=null;for(var binding:p.path("bindings"))if(binding.path("entity_id").asText().equals(target))scope=binding.path("scope_id").asText();
        assertNotNull(scope);String scopeId=scope;assertTrue(java.util.stream.StreamSupport.stream(b.path("entities").spliterator(),false).anyMatch(e->e.path("id").asText().equals(scopeId)&&e.path("exact_source_slice").asText().startsWith("switch")));
        assertEquals(1,java.util.stream.StreamSupport.stream(p.path("captures").spliterator(),false).filter(c->c.path("binding_id").asText().equals(target)).count());
    }
    @Test void acceptedDiskRecordsPreserveOrderAndRejectLaterByteAndLengthChanges()throws Exception {
        Path root=R4CoreTest.ROOT;String file="file:"+Hashing.sha256Hex("disk-control");
        var input=new WorkerSession.Input("control",file,"context:"+Hashing.sha256Hex("c"),"region:"+Hashing.sha256Hex("r"),"parse-unit:"+Hashing.sha256Hex("u"),"let n=1; n++;","MODULE",false);
        var result=new WorkerSession(root,TestSupport.node()).run("ANALYZE_UNIT","SEMANTIC",List.of(input));
        assertEquals(new ArrayList<>(result.lines()),WorkerSession.unitLines(result,"control"));
        Path path=result.job().resolve("result.jsonl");byte[] original=Files.readAllBytes(path),changed=original.clone();changed[2]^=1;Files.write(path,changed);
        assertThrows(Exception.class,()->WorkerSession.unitLines(result,"control"));assertThrows(Exception.class,()->result.lines().get(0));
        Files.write(path,original);assertEquals(result.lines().size(),WorkerSession.unitLines(result,"control").size());
        Files.writeString(path," ",StandardOpenOption.APPEND);assertThrows(Exception.class,()->WorkerSession.unitLines(result,"control"));
    }
    @Test void finalizationIndexesAreFreshAndPreserveExactEventsAndMirrors()throws Exception {
        ObjectNode b=R4CoreTest.analyze(R4CoreTest.input("index.js","function local(x){ return x; } const value=local(1); unknownHost(value);")).bundle();
        ObjectNode before=b.deepCopy();NativeFinalization.refresh(b);NativeValidation.canonicalOrder(b);assertEquals(before,b);
        NativeFinalization.validate(b);
        ArrayNode relations=(ArrayNode)b.path("relations");com.fasterxml.jackson.databind.JsonNode mirror=null;
        for(var r:relations)if(r.path("kind").asText().equals("INVOKES_DECLARED")){mirror=r;break;}
        assertNotNull(mirror);relations.add(mirror.deepCopy());assertThrows(Exception.class,()->NativeFinalization.validate(b));relations.remove(relations.size()-1);
        NativeFinalization.validate(b);
        var event=(ObjectNode)b.path("coverage").path("events").get(0);event.put("terminal_state","NOT_ATTEMPTED");assertThrows(Exception.class,()->NativeFinalization.validate(b));
        NativeFinalization.refresh(b);NativeValidation.canonicalOrder(b);assertEquals(before,b);
    }
    @Test void frozenManifestRequiresEverySourceAndRejectsChangedRawAndMetadata()throws Exception {
        Path dir=Files.createTempDirectory(Path.of("jobs"),"r14-custody-");
        byte[] source="export const n=1;".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(dir.resolve("source.js"),source);Files.writeString(dir.resolve("package-lock.json"),"large data stays outside semantic admission");
        ObjectNode entry=Json.obj("path","source.js","type","blob","mode","100644","size",source.length,"sha256",Hashing.sha256Hex(source),"mandatory_bytes",true,"semantic_input",true,"custody","RAW_BYTES_VERIFIED","disposition","REQUIRED_NATIVE_SOURCE");
        ObjectNode lock=Json.obj("path","package-lock.json","type","blob","mode","100644","size",Files.size(dir.resolve("package-lock.json")),"sha256",Hashing.sha256HexOfFile(dir.resolve("package-lock.json")),"mandatory_bytes",true,"semantic_input",false,"custody","RAW_BYTES_VERIFIED","disposition","CONFIGURATION_OR_LOCK_DATA");
        ObjectNode manifest=Json.obj("commit","frozen","entries",Json.arr(entry,lock),"case_collisions",Json.arr(),"submodules",Json.arr());Path path=dir.resolve("manifest.json");Files.write(path,Json.bytes(manifest));
        ObjectNode descriptor=Json.obj("manifest_path",path.toAbsolutePath().toString(),"raw_root",dir.toAbsolutePath().toString(),"sha256",Hashing.sha256HexOfFile(path));
        SortedMap<String,byte[]> inputs=new TreeMap<>();inputs.put("source.js",source);
        FrozenCustody good=new FrozenCustody(descriptor,"frozen",inputs);assertEquals(2,good.entries.size());
        assertThrows(Exception.class,()->new FrozenCustody(descriptor,"other",inputs));
        assertThrows(Exception.class,()->new FrozenCustody(descriptor,"frozen",new TreeMap<>()));
        entry.put("semantic_input",false);Files.write(path,Json.bytes(manifest));assertThrows(Exception.class,()->new FrozenCustody(descriptor,"frozen",inputs));
        descriptor.put("sha256",Hashing.sha256HexOfFile(path));assertThrows(Exception.class,()->new FrozenCustody(descriptor,"frozen",inputs));
        entry.put("semantic_input",true);Files.write(path,Json.bytes(manifest));descriptor.put("sha256",Hashing.sha256HexOfFile(path));
        Files.writeString(dir.resolve("package-lock.json"),"changed");assertThrows(Exception.class,()->new FrozenCustody(descriptor,"frozen",inputs));
    }
    @Test void frozenScientificBindingIgnoresLocationButRetainsCustodyIdentity()throws Exception {
        Path dir=Files.createTempDirectory(Path.of("jobs"),"r14-profile-");Files.writeString(dir.resolve("source.js"),"const x=1;");byte[] data=Files.readAllBytes(dir.resolve("source.js"));
        ArrayNode inventory=Json.arr(Json.obj("path","source.js","kind","FILE","raw_sha256",Hashing.sha256Hex(data)));
        Path manifest=dir.resolveSibling(dir.getFileName()+"-manifest.json");
        Files.write(manifest,Json.bytes(Json.obj("commit","frozen","entries",Json.arr(Json.obj("path","source.js","type","blob","mode","100644","size",data.length,"sha256",Hashing.sha256Hex(data),"mandatory_bytes",true,"semantic_input",true,"custody","RAW_BYTES_VERIFIED","disposition","REQUIRED_NATIVE_SOURCE")),"case_collisions",Json.arr(),"submodules",Json.arr())));
        ObjectNode policy=Json.obj("route","PROJECT_ROOTS_R9","repository_key","bounded-collection:r14-test","revision","frozen","input_root",dir.toAbsolutePath().toString(),"roots",Json.arr("."),"content_manifest_sha256",org.jsparser.identity.Keys.hash(inventory),"profiles",Json.arr(),"memberships",Json.arr(),"exclude",Json.arr(),"frozen_custody",Json.obj("manifest_path",manifest.toAbsolutePath().toString(),"raw_root",dir.toAbsolutePath().toString(),"sha256",Hashing.sha256HexOfFile(manifest)));
        Path request=dir.resolveSibling(dir.getFileName()+"-request.json");Files.write(request,Json.bytes(policy));
        ObjectNode first=new ProjectInventory(request).scientific();assertEquals(1,first.path("frozen_custody").size());
        Path relocated=Files.createTempDirectory(Path.of("jobs"),"r14-relocation-");Files.write(relocated.resolve("source.js"),data);
        policy.put("input_root",relocated.toAbsolutePath().toString());((ObjectNode)policy.path("frozen_custody")).put("raw_root",relocated.toAbsolutePath().toString());Files.write(request,Json.bytes(policy));
        assertEquals(first,new ProjectInventory(request).scientific());
        ((ObjectNode)policy.path("frozen_custody")).put("sha256","0".repeat(64));Files.write(request,Json.bytes(policy));assertThrows(Exception.class,()->new ProjectInventory(request));
    }
}
