package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Accounting is a closed delta; compare against the pre-repair algorithm on fixed bytes. */
class R14FinalDeliveryTest {
    static void strip(ObjectNode b) {
        ObjectNode catalog=(ObjectNode)ProcessAccounting.catalog(b);
        Set<String> ids=new HashSet<>(),evidence=new HashSet<>();
        for(JsonNode c:catalog.path("inventory_candidates"))if(c.path("observation_basis").asText().equals("CONTRACT_OBLIGATION")) {
            ids.add(c.path("id").asText());for(JsonNode e:c.path("output_fact_ids"))evidence.add(e.asText());
        }
        Json.removeIf((ArrayNode)catalog.path("inventory_candidates"),c->ids.contains(c.path("id").asText()));
        Json.removeIf((ArrayNode)catalog.path("evidence"),e->evidence.contains(e.path("id").asText()));
        Json.removeIf((ArrayNode)b.path("coverage").path("events"),e->ids.contains(e.path("candidate_id").asText()));
        for(JsonNode p:NativeFinalization.payloads(b))for(JsonNode f:p.path("coverage_families"))
            if(Set.of("JS.NORMALIZATION","JS.VALIDATION").contains(f.path("family").asText())) {
                ((ArrayNode)f.path("observed_candidate_ids")).removeAll();((ArrayNode)f.path("expected_output_fact_ids")).removeAll();
            }
        ObjectNode coverage=(ObjectNode)b.path("coverage");
        coverage.put("observed_candidates",coverage.path("observed_candidates").asInt()-ids.size());
        coverage.put("terminal_candidates",coverage.path("terminal_candidates").asInt()-ids.size());
        ObjectNode buckets=(ObjectNode)coverage.path("terminal_buckets");buckets.put("EMITTED",buckets.path("EMITTED").asInt()-ids.size());
    }
    static void delta(ObjectNode b) {
        ObjectNode c=(ObjectNode)ProcessAccounting.catalog(b);
        ProcessAccounting.declare(c.path("memberships"),c.path("implementation_configuration").path("host_binding").asText()).complete(b,c);
    }
    @Test void accountingDeltaMatchesFullRefreshOrdinaryAndStaged()throws Exception {
        for(boolean staged:List.of(false,true))try(var store=staged?new GraphSpill(R14ValidationScalingTest.ROOT,32,128L<<20):null) {
            ObjectNode original=R14ValidationScalingTest.control();byte[] expected=Json.bytes(original);
            ObjectNode b=staged?(ObjectNode)store.new Copier().copy(original):original;
            try(var active=store==null?null:store.activate()) {
                strip(b);delta(b);assertArrayEquals(expected,Json.bytes(b));
                NativeFinalization.refreshAfterUnchangedResolution(b);NativeValidation.canonicalOrder(b);
                assertArrayEquals(expected,Json.bytes(b));NativeValidation.validate(b,R14ValidationScalingTest.schema());
                ((ObjectNode)b.path("coverage").path("events").get(0)).put("terminal_state","NOT_ATTEMPTED");
                assertThrows(Exception.class,()->NativeValidation.validate(b,R14ValidationScalingTest.schema()));
            }
        }
    }
    @Test void sortedFastPathPreservesDuplicatesAndSourceOrder() {
        ArrayNode a=Json.arr(Json.obj("id","b","ordinal",0),Json.obj("id","a","ordinal",1),Json.obj("id","a","ordinal",2));
        NativeValidation.sort(a,"id");assertEquals(1,a.get(0).path("ordinal").asInt());assertEquals(2,a.get(1).path("ordinal").asInt());
        byte[] before=Json.bytes(a);NativeValidation.sort(a,"id");assertArrayEquals(before,Json.bytes(a));
    }
    @Test void resolverRowsCountCompletedConsumersAndPreserveFixedGraph()throws Exception {
        try(var pass=WorkProgress.begin("completed_row_control",-1)) {
            Iterator<Integer> rows=WorkProgress.completedRows(List.of(1,2)).iterator();
            assertTrue(rows.hasNext());assertEquals(0,pass.completed);
            assertEquals(1,rows.next());assertEquals(0,pass.completed);
            assertTrue(rows.hasNext());assertTrue(rows.hasNext());assertEquals(1,pass.completed);
            assertEquals(2,rows.next());assertFalse(rows.hasNext());assertEquals(2,pass.completed);
            for(int ignored:WorkProgress.completedRows(List.of(1,2)))break;
            assertEquals(2,pass.completed); // Interrupted rows are never claimed complete.
            pass.complete();
        }
        for(boolean staged:List.of(false,true))try(var store=staged?new GraphSpill(R14ValidationScalingTest.ROOT,32,128L<<20):null) {
            ObjectNode original=R14ValidationScalingTest.control();byte[] expected=Json.bytes(original);
            ObjectNode b=staged?(ObjectNode)store.new Copier().copy(original):original;
            try(var active=store==null?null:store.activate()) {
                List<JsonNode> inputs=new ArrayList<>(NativeFinalization.payloads(b));inputs.add(ProcessAccounting.catalog(b));
                // A unit is a consumed row, including payloads and sorted owner groups.
                // The combined evidence pass consumes each record once; only the two
                // rules below additionally consume input_ids. Derive the oracle from
                // the fixed fixture, independently of WorkProgress and ModuleSurfaces.
                long referenceRows=0,literalRows=0,propertyRows=0,evidenceRows=0,inputIdRows=0;
                Set<String> propertyOwners=new HashSet<>();
                for(JsonNode p:inputs) {
                    referenceRows+=p.path("references").size();literalRows+=p.path("literals").size();
                    propertyRows+=p.path("property_occurrences").size();evidenceRows+=p.path("evidence").size();
                    for(JsonNode r:p.path("property_occurrences"))propertyOwners.add(r.path("owner_id").asText());
                    for(JsonNode e:p.path("evidence"))if(Set.of("MODULE_OBJECT_USE_UNCERTAIN_R11","COMMONJS_OBJECT_BINDING_VALUE_R14").contains(e.path("rule_id").asText()))inputIdRows+=e.path("input_ids").size();
                }
                assertArrayEquals(new long[]{6,12,3,4,150,48,4},
                    new long[]{inputs.size(),referenceRows,literalRows,propertyRows,evidenceRows,inputIdRows,propertyOwners.size()},
                    "Fixed fixture: payloads, references, literals, properties, evidence, selected input IDs, owner groups");
                long expectedRows=inputs.size()+referenceRows+literalRows+propertyRows+evidenceRows+inputIdRows+propertyOwners.size();
                if(store!=null)store.flushAndEvict(); // Exercise reloaded rows in the staged variant.
                long start=WorkProgress.globalCompleted;
                try(var parent=WorkProgress.begin("module_surfaces_parent",-1)) {
                    ModuleSurfaces surfaces=new ModuleSurfaces(inputs);
                    assertSame(parent,WorkProgress.CURRENT.get());assertEquals(0,parent.completed);
                    assertEquals(expectedRows,WorkProgress.globalCompleted-start);
                    assertFalse(surfaces.references.isEmpty());parent.complete();
                }
                assertArrayEquals(expected,Json.bytes(b));
            }
        }
    }
    public static void main(String[] args)throws Exception {
        Path root=TestSupport.root(),path=Path.of(args[0]);
        String before=org.jsparser.common.Hashing.sha256HexOfFile(path);
        try(var graph=GraphSpill.configured(root);var active=graph==null?null:graph.activate()) {
            ObjectNode b=(ObjectNode)Json.readStream(path,1L<<30);
            List<JsonNode> inputs=new ArrayList<>(NativeFinalization.payloads(b));inputs.add(ProcessAccounting.catalog(b));
            new ModuleSurfaces(inputs);Json.compareStream(path,b,1L<<30);strip(b);delta(b);
            var comparison=Json.compareStream(path,b,1L<<30);
            NativeValidation.validate(b,PackageDelivery.schema(root));
            if(!before.equals(comparison.sha256()))throw new AssertionError("Fixed graph changed");
            Json.writeNew(Path.of(args[1]),Json.obj("fixed_graph_sha256",before,"bytes",comparison.bytes(),"module_surface_indexing","EXACT_BYTES_EQUAL","accounting_reconstruction","EXACT_BYTES_EQUAL","full_native_validation","PASS","source_reparse",false));
        }
    }
}
