package org.jsparser;

import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class R14SliceTelemetryTest {
    @Test void liveCountersDoNotReadOrMutateActiveGraph()throws Exception {
        try(var store=new GraphSpill(TestSupport.root(),2,16L<<20);var defs=new ExactNodeIndex();var candidates=new ExactNodeIndex()){
            var ordinary=Json.obj("id","ordinary");defs.put("ordinary",ordinary);
            try(var active=store.activate()){
                var fact=Json.obj("id","fact","value",7);defs.put("fact",fact);candidates.put("candidate",Json.obj("id","candidate"));
                store.flushAndEvict();long reads=store.read,writes=store.written,version=store.mutationVersion;int containers=store.containers;
                var row=IndexTelemetry.snapshot("unit-test",defs,null,candidates);
                assertEquals(2,row.path("public_definitions").path("entries").asInt());assertEquals(1,row.path("candidates").path("entries").asInt());
                assertEquals(1,row.path("public_definitions").path("ordinary_node_roots").asInt());assertEquals(0,row.path("public_definitions").path("stored_wrapper_roots").asInt());
                assertFalse(row instanceof GraphSpill.Stored);assertFalse(row.path("public_definitions") instanceof GraphSpill.Stored);
                assertEquals(reads,store.read);assertEquals(writes,store.written);assertEquals(version,store.mutationVersion);assertEquals(containers,store.containers);
                assertTrue(row.has("natural_post_gc_status"));assertEquals(7,defs.get("fact").path("value").asInt());assertSame(ordinary,defs.get("ordinary"));
            }
        }
    }
    @Test void telemetryIsOptInAndProgressBound()throws Exception {
        Path dir=Files.createTempDirectory("r14-slice-telemetry-");String progress=dir.resolve("work.tsv").toString();
        try {
            System.setProperty("jsparser.progress.file",progress);System.clearProperty("jsparser.resources.index_telemetry");
            IndexTelemetry.record("off",null,null,null);assertFalse(Files.exists(Path.of(progress+".indexes.jsonl")));
            System.setProperty("jsparser.resources.index_telemetry","1");
            try(var pass=WorkProgress.begin("telemetry-control",1)){pass.add(1);pass.complete();}
            var lines=Files.readAllLines(Path.of(progress+".indexes.jsonl"));assertEquals(2,lines.size());
            assertEquals("telemetry-control:START",Json.MAPPER.readTree(lines.get(0)).path("phase").asText());
            assertEquals("telemetry-control:COMPLETE",Json.MAPPER.readTree(lines.get(1)).path("phase").asText());
        } finally {System.clearProperty("jsparser.resources.index_telemetry");System.clearProperty("jsparser.progress.file");}
    }
}
