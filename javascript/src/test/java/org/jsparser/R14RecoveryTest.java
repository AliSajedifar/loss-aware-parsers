package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class R14RecoveryTest {
    static final Path ROOT=TestSupport.root();
    @Test void stableStoredIdentityDoesNotHideDistinctDefinitionsOrOccurrences()throws Exception {
        try(var store=new GraphSpill(ROOT,1,32L<<20)){
            JsonNode a=store.new Copier().copy(Json.obj("id","test:1","values",Json.arr(1,2)));
            int id=((GraphSpill.Stored)a).storeId();store.flushAndEvict();store.live.clear();
            JsonNode wrapper=store.new Obj(id);assertNotSame(a,wrapper);
            ObjectNode root=Json.obj("a",a,"b",wrapper);assertEquals(3,GraphWalk.unique(root,"identity_control",n->{}));assertEquals(1,NativeFinalization.definitions(root).size());
            root.set("conflict",store.new Copier().copy(Json.obj("id","test:1","values",Json.arr(9))));
            assertThrows(IllegalArgumentException.class,()->NativeFinalization.definitions(root));
        }
        ObjectNode b=R4CoreTest.analyze(R4CoreTest.input("multiplicity.js","const n=1; export function f(){return n;} f();")).bundle();
        ((ArrayNode)b.path("entities")).add(b.path("entities").get(0));
        assertThrows(IllegalArgumentException.class,()->NativeValidation.validate(b,R4CoreTest.schema()));
    }
    @Test void chunkMutationCursorVisibilityAndNoopWritesSurviveEviction()throws Exception {
        try(var store=new GraphSpill(ROOT,1,64L<<20)){
            ArrayNode original=Json.arr();for(int i=0;i<600;i++)original.add(i);
            ArrayNode array=(ArrayNode)store.new Copier().copy(original);store.flushAndEvict();
            Iterator<JsonNode> cursor=array.iterator();assertEquals(0,cursor.next().asInt());array.set(1,Json.node(900));assertEquals(900,cursor.next().asInt());original.set(1,Json.node(900));
            cursor.remove();original.remove(1);assertThrows(IllegalStateException.class,cursor::remove);
            array.insert(129,777);original.insert(129,777);array.remove(255);original.remove(255);array.add(601);original.add(601);
            store.flushAndEvict();assertArrayEquals(Json.bytes(original),Json.bytes(array));long before=store.written;
            for(int i=0;i<array.size();i++)array.set(i,array.get(i));store.flushAndEvict();assertEquals(before,store.written);
            try(var raw=new java.io.RandomAccessFile(store.file.toFile(),"rw")){raw.setLength(1);}
            assertThrows(java.io.UncheckedIOException.class,array::size);
        }
    }
    @Test void byteCacheBudgetEvictsEvenWhenPageCountFits()throws Exception {
        System.setProperty("jsparser.resources.graph_cache_bytes","32768");
        try(var store=new GraphSpill(ROOT,1024,64L<<20)){
            ArrayNode rows=Json.arr();for(int i=0;i<300;i++)rows.add(Json.obj("n",i,"text","x".repeat(256)));
            JsonNode graph=store.new Copier().copy(rows);store.flushAndEvict();Json.bytes(graph);
            assertTrue(store.evictions>0);assertTrue(store.cache.size()<1024);
            assertTrue(store.residentBytes<=store.cacheByteCap||store.cache.size()==1);
        }finally{System.clearProperty("jsparser.resources.graph_cache_bytes");}
    }
    @Test void unchangedFinalizationAndOrderingWriteNoPagesButRepairChanges()throws Exception {
        ObjectNode original=R4CoreTest.analyze(R4CoreTest.input("stable.js","function f(n){return n;} f(1); unknown();")).bundle();
        try(var store=new GraphSpill(ROOT,2,128L<<20)){
            ObjectNode graph=(ObjectNode)store.new Copier().copy(original);store.flushAndEvict();long before=store.written;
            try(var scope=store.activate()){NativeFinalization.refreshAfterUnchangedResolution(graph);NativeValidation.canonicalOrder(graph);}
            store.flushAndEvict();assertEquals(before,store.written,"stable refresh/order must not dirty or allocate graph records");assertArrayEquals(Json.bytes(original),Json.bytes(graph));
            ObjectNode event=(ObjectNode)graph.path("coverage").path("events").get(0);event.put("terminal_state","NOT_ATTEMPTED");
            try(var scope=store.activate()){NativeFinalization.refreshAfterUnchangedResolution(graph);}
            store.flushAndEvict();assertTrue(store.written>before);assertArrayEquals(Json.bytes(original),Json.bytes(graph));
            ObjectNode after=graph.deepCopy();NativeFinalization.refresh(after);NativeValidation.canonicalOrder(after);assertArrayEquals(Json.bytes(graph),Json.bytes(after),"invariant route equals ordinary mirror rebuilding");
        }
    }
    @Test void checkpointOnlyCliVerifiesClosedBytesAndRejectsBindingAndTruncation()throws Exception {
        Path parent=Files.createTempDirectory(ROOT.resolve("output"),"r14-recovery-checkpoint-"),attempt=parent.resolve("complete");
        PackageCli.main(new String[]{"checkpoint",ROOT.toString(),"oracle",attempt.toString()});
        var binding=PackageInput.capture(ROOT,"oracle");JsonNode cp=PackageDelivery.verifyCheckpoint(ROOT,attempt,binding);
        assertEquals(Set.of("semantic/bundle.json"),PackageDelivery.members(attempt.resolve("stage")));
        assertFalse(Files.exists(attempt.resolve("package")));assertEquals("CHECKPOINT_READY_NOT_PUBLISHED",Json.read(attempt.resolve("checkpoint-result.json"),1048576).path("status").asText());
        ObjectNode b=(ObjectNode)Json.readStream(attempt.resolve("stage/semantic/bundle.json"),PackageDelivery.MEMBER_CAP);NativeValidation.validate(b,PackageDelivery.schema(ROOT));
        assertTrue(com.networknt.schema.SchemaRegistry.withDefaultDialect(com.networknt.schema.SpecificationVersion.DRAFT_2020_12).getSchema(PackageDelivery.schema(ROOT)).validate(b).isEmpty());
        Path evidence=ROOT.resolve(System.getProperty("r14.final.evidence", "target/test-output/r14-recovery-20260921/control"));Files.createDirectories(evidence);
        for(String f:List.of("checkpoint.json","checkpoint-result.json","input-bindings.json","measurements.json"))Files.copy(attempt.resolve(f),evidence.resolve(f));
        Files.copy(attempt.resolve("stage/semantic/bundle.json"),evidence.resolve("bundle.json"));
        for(String field:List.of("policy","fresh_source_membership","host_binding","worker_binding")){ObjectNode bad=binding.deepCopy();bad.put(field,"changed");assertThrows(Exception.class,()->PackageDelivery.verifyCheckpoint(ROOT,attempt,bad));}
        ObjectNode largeBinding=binding.deepCopy();largeBinding.put("metadata_capacity_control","x".repeat(1100000));ObjectNode largeCp=cp.deepCopy();largeCp.set("request_binding",largeBinding);
        Files.write(attempt.resolve("checkpoint.json"),Json.bytes(largeCp));assertThrows(Exception.class,()->PackageDelivery.verifyCheckpoint(ROOT,attempt,largeBinding));
        try{System.setProperty("jsparser.resources.checkpoint_metadata_bytes","2097152");PackageDelivery.verifyCheckpoint(ROOT,attempt,largeBinding);assertThrows(Exception.class,()->PackageDelivery.verifyCheckpoint(ROOT,attempt,binding));}
        finally{System.clearProperty("jsparser.resources.checkpoint_metadata_bytes");Files.write(attempt.resolve("checkpoint.json"),Json.bytes(cp));}
        Files.writeString(attempt.resolve("stage/semantic/bundle.json"),"{}",StandardOpenOption.TRUNCATE_EXISTING);assertThrows(Exception.class,()->PackageDelivery.verifyCheckpoint(ROOT,attempt,binding));
        Json.writeNew(evidence.resolve("assertions.json"),Json.obj("exact_stage_membership",true,"ordinary_boundary_verified",true,"native_validation",true,"default_schema_validation",true,"four_binding_mutations_rejected",true,"metadata_default_cap_rejected",true,"explicit_metadata_cap_preserves_binding_rejection",true,"truncation_rejected",true,"semantic_member",cp.path("semantic_member")));
    }
}
