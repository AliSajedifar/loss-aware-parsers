package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class R14IndexMemoryTest {
    static final Path ROOT=TestSupport.root();
    @Test void exactKeysStoreQualificationReleaseAndBoundedWeakMetadata()throws Exception {
        try(var a=new GraphSpill(ROOT,2,64L<<20);var b=new GraphSpill(ROOT,2,64L<<20);var index=new ExactNodeIndex()){
            ObjectNode first=(ObjectNode)a.new Copier().copy(Json.obj("id","record:a","value",1));
            ObjectNode second=(ObjectNode)b.new Copier().copy(Json.obj("id","record:b","value",2));
            assertEquals(((GraphSpill.Stored)first).storeId(),((GraphSpill.Stored)second).storeId());
            index.put("record:a",first);index.put("record:b",second);
            for(String key:List.of("Aa","BB","prefix:"+"0".repeat(64),"other:"+"0".repeat(64),"prefix:"+"f".repeat(64),"prefix:"+"F".repeat(64),"é😀:identity"))index.put(key,Json.obj("key",key));
            for(var e:index.entrySet())assertSame(e.getValue(),index.get(e.getKey()));
            JsonNode prior=index.get("Aa");ObjectNode replacement=Json.obj("replacement",true);assertSame(prior,index.put("Aa",replacement));assertSame(replacement,index.get("Aa"));
            for(int i=0;i<12000;i++)a.factory.objectNode().put("i",i);
            assertTrue(a.live.size()<=GraphSpill.LIVE_LIMIT);a.flushAndEvict();b.flushAndEvict();
            ((ObjectNode)index.get("record:a")).put("value",9);assertEquals(9,first.path("value").asInt());assertEquals(2,index.get("record:b").path("value").asInt());
            first.put("value",10);assertEquals(10,index.get("record:a").path("value").asInt());
            assertEquals(0,index.metrics().path("stored_wrapper_roots").asInt());assertEquals(7,index.metrics().path("ordinary_node_roots").asInt());
            index.close();assertThrows(IllegalStateException.class,()->index.get("record:a"));
        }
    }
    @Test void packedOrderingMatchesStringOrderingAndKeepsDuplicateOccurrences()throws Exception {
        List<String> keys=new ArrayList<>(List.of("Aa","BB","a","a:0","a:"+"0".repeat(64),"a:"+"f".repeat(64),"b:"+"0".repeat(64),"é","😀","\uE000"));
        Random random=new Random(31);for(int i=0;i<3000;i++)keys.add(R14IndexMemoryWorkload.id("candidate",random.nextInt(100000)));
        try(var index=new ExactNodeIndex()){
            for(String key:keys)index.put(key,Json.obj("id",key));List<String> distinct=new ArrayList<>(index.keySet());
            for(int i=0;i<10000;i++){int a=random.nextInt(index.size()),b=random.nextInt(index.size());assertEquals(Integer.signum(distinct.get(a).compareTo(distinct.get(b))),Integer.signum(index.compareKeys(a,b)));}
        }
        ArrayNode rows=Json.arr(Json.obj("id","b","ordinal",0),Json.obj("id","a","ordinal",1),Json.obj("id","a","ordinal",2));
        var sort=NativeValidation.class.getDeclaredMethod("sort",ArrayNode.class,String.class);sort.setAccessible(true);sort.invoke(null,rows,"id");
        assertEquals(List.of(1,2,0),List.of(rows.get(0).path("ordinal").asInt(),rows.get(1).path("ordinal").asInt(),rows.get(2).path("ordinal").asInt()));
    }
    @Test void productionEventsRejectLostCandidatesMissingFactsAndStaleState()throws Exception {
        try(var store=new GraphSpill(ROOT,2,64L<<20)){
            ObjectNode root=R14IndexMemoryWorkload.input(store,40,1);NativeFinalization.validate(root);
            ObjectNode event=(ObjectNode)root.path("coverage").path("events").get(0);event.put("terminal_state","NOT_ATTEMPTED");assertThrows(IllegalArgumentException.class,()->NativeFinalization.validate(root));event.put("terminal_state","EMITTED");
            ObjectNode candidate=(ObjectNode)root.path("extensions").get(0).path("payload").path("native_candidate_universe").get(0);
            String original=candidate.path("output_fact_ids").get(0).asText();((ArrayNode)candidate.path("output_fact_ids")).set(0,Json.node("reference:missing"));assertThrows(IllegalArgumentException.class,()->NativeFinalization.validate(root));((ArrayNode)candidate.path("output_fact_ids")).set(0,Json.node(original));
            ((ArrayNode)root.path("coverage").path("events")).remove(0);assertThrows(IllegalArgumentException.class,()->NativeFinalization.validate(root));
            ((ArrayNode)root.path("facts")).add(store.new Copier().copy(Json.obj("id",original,"different",true)));assertThrows(IllegalArgumentException.class,()->NativeFinalization.definitions(root));
        }
    }
    @Test void sameCandidateScientificBytesBothValidationRoutesAndFreshMutations()throws Exception {
        var inputs=List.of(R4CoreTest.input("lib.js","export function f(x){return ()=>x++;} export const items=[1,,3];"),R4CoreTest.input("use.js","import {f} from './lib.js'; class C { field=1; method(v){return f(v);} } f(1); unknown();"));
        ObjectNode original=R4CoreTest.analyze(inputs.toArray(DevelopmentAnalysis.Input[]::new)).bundle();
        NativeValidation.validate(original,R4CoreTest.schema());byte[] expected=Json.bytes(original);
        try(var store=new GraphSpill(ROOT,2,128L<<20)){
            ObjectNode staged=(ObjectNode)store.new Copier().copy(original);store.flushAndEvict();
            try(var scope=store.activate()){NativeFinalization.refreshAfterUnchangedResolution(staged);NativeValidation.canonicalOrder(staged);}
            NativeValidation.validate(staged,R4CoreTest.schema());assertArrayEquals(expected,Json.bytes(staged));
            // Mutation after a completed validation cannot reuse a prior generation's lookup.
            ObjectNode bad=original.deepCopy();((ObjectNode)bad.path("entities").get(0)).put("id","entity:"+"0".repeat(64));assertThrows(IllegalArgumentException.class,()->NativeValidation.validate(bad,R4CoreTest.schema()));
            ObjectNode event=(ObjectNode)staged.path("coverage").path("events").get(0);event.put("terminal_state","NOT_ATTEMPTED");assertThrows(IllegalArgumentException.class,()->NativeValidation.validate(staged,R4CoreTest.schema()));
            try(var scope=store.activate()){NativeFinalization.refreshAfterUnchangedResolution(staged);NativeValidation.canonicalOrder(staged);}assertArrayEquals(expected,Json.bytes(staged));
            Path evidence=ROOT.resolve(System.getProperty("r14.final.evidence", "target/test-output/r14-index-memory"));Files.createDirectories(evidence);Files.write(evidence.resolve("same-candidate.json"),Json.bytes(Json.obj("source_files",2,"source_byte_lengths",Json.arr(inputs.get(0).bytes().length,inputs.get(1).bytes().length),"same_candidate_exact_bytes",true,"bytes",expected.length,"sha256",org.jsparser.common.Hashing.sha256Hex(expected),"validate_core",true,"validate",true,"mutated_id_and_stale_event_rejected",true,"refreshed_bytes_equal",true)));
        }
    }
    @Test void finiteHealthRuleRejectsThrashingButAcceptsHealthyAndReclaimingWork()throws Exception {
        Path log=Files.createTempFile(ROOT.resolve(System.getProperty("r14.final.evidence", "target/test-output/r14-index-memory")),"gc-rule-",".log");
        Files.writeString(log,"[1s] GC(0) Pause Young (Normal) 100M->90M(192M) 10.500ms\n[2s] GC(1) Concurrent Mark Cycle 999.000ms\n[3s] GC(1) Pause Remark 3.500ms\n");
        HeapHealth.PauseLog parser=new HeapHealth.PauseLog();assertEquals(14,parser.read(log));assertEquals(14,parser.read(log));Files.writeString(log,"[4s] GC(2) Pause Full 190M->190M(192M) 5.000ms",StandardOpenOption.APPEND);assertEquals(14,parser.read(log));Files.writeString(log,"\n",StandardOpenOption.APPEND);assertEquals(19,parser.read(log));
        HeapHealth.Rule healthy=new HeapHealth.Rule(),thrash=new HeapHealth.Rule(),reclaiming=new HeapHealth.Rule(),pressured=new HeapHealth.Rule();boolean stopped=false,pressureStop=false;
        for(int sec=0;sec<=150;sec++){
            assertFalse(healthy.accept(new HeapHealth.Sample(sec*1000,sec*100,sec*1000,950,1000,1L<<30)));
            assertFalse(reclaiming.accept(new HeapHealth.Sample(sec*1000,sec*960,sec,Math.max(200,990-sec*3),1000,1L<<30)));
            stopped|=thrash.accept(new HeapHealth.Sample(sec*1000,sec*960,sec,980,1000,1L<<30));
            boolean p=pressured.accept(new HeapHealth.Sample(sec*1000,sec*960,sec,980,1000,128L<<20));if(p){pressureStop=true;assertTrue(sec>=59);}
        }assertTrue(stopped);assertTrue(pressureStop);
    }
    @Test void exceptionalPassExitIsNotCompletion()throws Exception {
        Path path=Files.createTempFile(ROOT.resolve(System.getProperty("r14.final.evidence", "target/test-output/r14-index-memory")),"progress-control-",".tsv");System.setProperty("jsparser.progress.file",path.toString());
        try{
            try(var pass=WorkProgress.begin("failure_control",1)){pass.add(1);}assertTrue(Files.readString(path).contains("\tEXIT\t"));
            try(var pass=WorkProgress.begin("success_control",1)){pass.add(1);pass.complete();}assertTrue(Files.readString(path).contains("\tCOMPLETE\t"));
        }finally{System.clearProperty("jsparser.progress.file");}
    }
}
