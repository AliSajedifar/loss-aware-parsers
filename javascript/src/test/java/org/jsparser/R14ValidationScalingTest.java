package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Same serialized scientific graph under frozen old and current validators; no source rerun. */
class R14ValidationScalingTest {
    static final Path ROOT=TestSupport.root(),EVIDENCE=ROOT.resolve(System.getProperty("r14.final.evidence", "target/test-output/r14-validation-scaling"));
    static ObjectNode control()throws Exception{return (ObjectNode)Json.read(ROOT.resolve("src/test/resources/r14-validation-scaling/immutable-control.json"),2L<<20);}
    static JsonNode schema()throws Exception{return R4CoreTest.schema();}
    static ObjectNode first(JsonNode root,Predicate<JsonNode> condition){
        if(root.isObject()&&condition.test(root))return (ObjectNode)root;
        if(root.isContainerNode())for(JsonNode child:root){ObjectNode found=first(child,condition);if(found!=null)return found;}return null;
    }
    static ObjectNode need(JsonNode root,Predicate<JsonNode> condition){return Objects.requireNonNull(first(root,condition),"mutation anchor");}
    static void validate(ObjectNode b,boolean old)throws Exception{if(old)R14LegacyNativeValidation.validate(b,schema());else NativeValidation.validate(b,schema());}
    @Test void fixedSerializedOrdinaryAndStagedVerdictsAndPurity()throws Exception {
        ObjectNode ordinary=control();JsonNode schema=schema();byte[] before=Json.bytes(ordinary);validate(ordinary,true);validate(ordinary,false);assertArrayEquals(before,Json.bytes(ordinary));
        try(var store=new GraphSpill(ROOT,32,128L<<20)){
            ObjectNode staged=(ObjectNode)store.new Copier().copy(ordinary);store.flushAndEvict();long writes=store.written;
            try(var active=store.activate()){R14LegacyNativeValidation.validateCore(staged,schema);NativeValidation.validateCore(staged,schema);}
            store.flushAndEvict();assertEquals(writes,store.written);assertArrayEquals(before,Json.bytes(staged));
            validate(staged,true);validate(staged,false);assertArrayEquals(before,Json.bytes(staged));
            ((ObjectNode)staged.path("coverage").path("events").get(0)).put("terminal_state","NOT_ATTEMPTED");
            assertThrows(Exception.class,()->validate(staged,false));assertThrows(Exception.class,()->validate(staged,true));
        }
    }
    @Test void frozenOldAndFusedChecksRejectDistinctMutations()throws Exception {
        LinkedHashMap<String,Consumer<ObjectNode>> edits=new LinkedHashMap<>();
        edits.put("original-custody",b->((ObjectNode)b.path("source_files").get(0)).put("original_hash","0".repeat(64)));
        edits.put("span-coordinate",b->need(b,n->n.has("start_original_byte")).put("start_original_byte",99999));
        edits.put("exact-source",b->need(b,n->n.has("exact_source_slice")&&n.has("span")).put("exact_source_slice","not the source"));
        edits.put("name-coordinate",b->((ObjectNode)need(b,n->n.has("name_span")).path("name_span")).put("start_original_byte",99999));
        edits.put("callee-coordinate",b->((ObjectNode)need(b,n->n.has("callee_span")).path("callee_span")).put("end_original_byte",99999));
        edits.put("dangling-reference",b->((ObjectNode)b.path("invocation_sites").get(0)).put("caller_id","exec:"+"0".repeat(64)));
        edits.put("opposite-kind",b->((ObjectNode)b.path("invocation_sites").get(0)).set("caller_id",need(b.path("entities"),n->n.path("kind").asText().equals("BINDING")).path("id")));
        edits.put("duplicate-distinct-id",b->((ArrayNode)b.path("entities")).add(b.path("entities").get(0).deepCopy()));
        edits.put("duplicate-occurrence",b->((ArrayNode)b.path("entities")).add(b.path("entities").get(0)));
        edits.put("missing-id",b->((ObjectNode)b.path("entities").get(0)).remove("id"));
        edits.put("wrong-hash",b->((ObjectNode)b.path("entities").get(0)).put("semantic_key","changed identity"));
        edits.put("conflicting-id",b->{ObjectNode copy=b.path("entities").get(0).deepCopy();copy.put("semantic_key","conflicting identity");((ArrayNode)b.path("entities")).add(copy);});
        edits.put("missing-candidate",b->((ArrayNode)need(b,n->n.path("native_candidate_universe").size()>0).path("native_candidate_universe")).remove(0));
        edits.put("ordered-element-ordinal",b->{ObjectNode element=need(b,n->n.has("sequence_id")&&n.has("ordinal")&&n.has("id"));element.put("ordinal",element.path("ordinal").asInt()+1);});
        edits.put("owner-context",b->need(b.path("entities"),n->n.has("owner_id")).put("context_id","context:"+"0".repeat(64)));
        edits.put("resolution-algebra",b->need(b,n->n.has("requested")&&n.path("status").asText().equals("RESOLVED_LOCAL")).put("candidate_completeness","UNENUMERATED"));
        edits.put("stale-candidate-event",b->((ObjectNode)b.path("coverage").path("events").get(0)).put("terminal_state","NOT_ATTEMPTED"));
        edits.put("stale-resolution-mirror",b->((ObjectNode)need(b.path("relations"),n->n.has("source_occurrence_id")&&n.has("target_reference")).path("target_reference")).put("stable_id",need(b.path("entities"),n->n.path("kind").asText().equals("PROGRAM")).path("id").asText()));
        edits.put("declared-set-order",b->{ArrayNode a=(ArrayNode)need(b,n->n.path("requirement_refs").size()>1).path("requirement_refs");JsonNode v=a.get(0);a.set(0,a.get(1));a.set(1,v);});
        edits.put("source-map-range",b->((ObjectNode)need(b,n->n.has("source_segments")).path("source_segments").get(0)).put("start_original_byte",99999));
        edits.put("process-accounting-evidence-after-validation",b->need(ProcessAccounting.catalog(b),n->n.path("rule_id").asText().equals(ProcessAccounting.RULES.getLast())).put("description","SATISFIED without a check"));
        ArrayNode outcomes=Json.arr();
        for(var edit:edits.entrySet()){
            ObjectNode b=control();if(edit.getKey().contains("after-validation")){validate(b,true);validate(b,false);}edit.getValue().accept(b);
            Exception old=assertThrows(Exception.class,()->validate(b,true),edit.getKey()+" old");Exception current=assertThrows(Exception.class,()->validate(b,false),edit.getKey()+" fused");
            outcomes.add(Json.obj("mutation",edit.getKey(),"old_rejected",true,"fused_rejected",true,"old_reason",old.toString(),"fused_reason",current.toString()));
        }
        Files.write(EVIDENCE.resolve("mutation-verdicts.json"),Json.bytes(outcomes));
    }
    @Test void fusionRetainsActiveDiagnosticsAndOccurrenceCoverage()throws Exception {
        ObjectNode b=control();JsonNode schema=schema();
        // Add a well-shaped but unreferenced diagnostic; it must reach the stale-diagnostic predicate.
        ObjectNode d=need(b.path("diagnostics"),n->n.path("code").asText().equals("JS-STATIC-TARGET-UNKNOWN")).deepCopy();d.put("diagnostic_id","diagnostic:"+"0".repeat(64));((ArrayNode)b.path("diagnostics")).add(d);
        assertEquals("STALE_RESOLUTION_DIAGNOSTIC",assertThrows(Exception.class,()->R14LegacyNativeValidation.validate(b,schema)).getMessage());
        assertEquals("STALE_RESOLUTION_DIAGNOSTIC",assertThrows(Exception.class,()->NativeValidation.validate(b,schema)).getMessage());
        Path work=EVIDENCE.resolve("predicate-control.tsv");System.setProperty("jsparser.progress.file",work.toString());System.setProperty("jsparser.resources.index_telemetry","1");
        try {NativeValidation.validate(control(),schema);}finally{System.clearProperty("jsparser.progress.file");System.clearProperty("jsparser.resources.index_telemetry");}
        JsonNode counts=Files.readAllLines(Path.of(work+".indexes.jsonl")).stream().map(s->{try{return Json.MAPPER.readTree(s);}catch(Exception e){throw new RuntimeException(e);}}).filter(n->n.has("validation_predicates")).reduce((a,c)->c).orElseThrow().path("validation_predicates");
        long[] expected={0,0,0};count(control(),expected);
        assertEquals(expected[0],counts.path("container_occurrences").asLong());assertEquals(expected[1],counts.path("object_occurrences").asLong());assertEquals(expected[2],counts.path("span_coordinate_checks").asLong());
        assertTrue(counts.path("mapped_fact_checks").asInt()>0);assertTrue(counts.path("resolution_question_checks").asInt()>0);
    }
    static void count(JsonNode n,long[] c){if(n.isContainerNode()){c[0]++;if(n.isObject()){c[1]++;if(n.has("start_original_byte"))c[2]++;}for(JsonNode child:n)count(child,c);}}

    @Test void projectedDefinitionsMatchFrozenCollectorAndReloadedStores()throws Exception {
        ObjectNode b=control();JsonNode schema=schema();long[] oldCounts={0,0,0};count(b,oldCounts);
        var old=R14LegacyNativeValidation.class.getDeclaredMethod("collectDefinitions",JsonNode.class,Map.class);old.setAccessible(true);
        try(ExactNodeIndex expected=new ExactNodeIndex();ExactNodeIndex actual=new ExactNodeIndex()){
            old.invoke(null,b,expected);var counts=DefinitionTraversal.collect(b,schema,actual,true);
            assertEquals(expected.keySet(),actual.keySet());for(String key:expected.keySet())assertSame(expected.get(key),actual.get(key));
            assertTrue(counts.containers<oldCounts[0]/2);assertEquals(expected.size(),counts.definitions);
            ObjectNode report=counts.json();report.put("old_container_occurrences",oldCounts[0]).put("old_definition_count",expected.size());
            Files.write(EVIDENCE.resolve("definition-work-control.json"),Json.bytes(report));
        }
        // Both IDs are legal in a small closed role. Plans cannot use public IDs or
        // unqualified store handles as visited keys, even after wrapper recreation.
        JsonNode rowSchema=Json.obj("type","object","additionalProperties",false,"properties",Json.obj("id",Json.obj("type","string"),"context",Json.obj("type","string")));
        JsonNode arraySchema=Json.obj("type","array","items",rowSchema);
        try(var a=new GraphSpill(ROOT,1,64L<<20);var c=new GraphSpill(ROOT,1,64L<<20)){
            ObjectNode x=(ObjectNode)a.new Copier().copy(Json.obj("id","record:a","context","first"));
            ObjectNode y=(ObjectNode)c.new Copier().copy(Json.obj("id","record:b","context","second"));
            int handle=((GraphSpill.Stored)x).storeId();assertEquals(handle,((GraphSpill.Stored)y).storeId());
            a.flushAndEvict();c.flushAndEvict();a.live.clear();c.live.clear();
            JsonNode reloaded=a.node(handle);assertNotSame(x,reloaded);
            ArrayNode pair=Json.arr(reloaded,c.node(handle));
            compareDefinitions(old,pair,arraySchema,false);
            pair.add(x);compareDefinitions(old,pair,arraySchema,true);pair.remove(2);
            y.put("id","record:a");compareDefinitions(old,pair,arraySchema,true);
        }
        // An open dictionary's arbitrary ID key retains the old collector's meaning.
        compareDefinitions(old,Json.obj("id","parameter-id"),Json.obj("type","object","additionalProperties",Json.obj("type","string")),false);
        ObjectNode shared=Json.obj("id","shared");
        compareDefinitions(old,Json.arr(shared,shared),arraySchema,true);
        // Nested diagnostic/analysis definitions and unknown roles use the full fallback.
        compareDefinitions(old,Json.obj("nested",Json.arr(Json.obj("diagnostic_id","d"),Json.obj("analysis_id","a"))),Json.obj(),false);
    }
    static void compareDefinitions(java.lang.reflect.Method old,JsonNode graph,JsonNode schema,boolean rejects)throws Exception {
        try(ExactNodeIndex expected=new ExactNodeIndex();ExactNodeIndex actual=new ExactNodeIndex()){
            if(rejects){assertThrows(Exception.class,()->old.invoke(null,graph,expected));assertThrows(IllegalArgumentException.class,()->DefinitionTraversal.collect(graph,schema,actual,true));}
            else{old.invoke(null,graph,expected);DefinitionTraversal.collect(graph,schema,actual,true);assertEquals(expected.keySet(),actual.keySet());for(String key:expected.keySet())assertSame(expected.get(key),actual.get(key));}
        }
    }
    @Test void sharedReferenceContainerRetainsBothSchemaRoles()throws Exception {
        ObjectNode shared=Json.obj("target","missing");ObjectNode graph=Json.obj("untyped",shared,"typed",shared);
        JsonNode schema=Json.obj("properties",Json.obj("untyped",Json.obj("properties",Json.obj("target",Json.obj("type","string"))),"typed",Json.obj("properties",Json.obj("target",Json.obj("$ref","#/$defs/id")))));
        for(Class<?> validator:List.of(R14LegacyNativeValidation.class,NativeValidation.class)){
            var refs=validator.getDeclaredMethod("references",JsonNode.class,JsonNode.class,JsonNode.class,Map.class);refs.setAccessible(true);
            try(ExactNodeIndex ids=new ExactNodeIndex()){
                assertThrows(java.lang.reflect.InvocationTargetException.class,()->refs.invoke(null,graph,schema,Json.obj(),ids));
                ids.put("missing",shared);refs.invoke(null,graph,schema,Json.obj(),ids);
                shared.put("target","mutated");assertThrows(java.lang.reflect.InvocationTargetException.class,()->refs.invoke(null,graph,schema,Json.obj(),ids));shared.put("target","missing");
            }
        }
    }
}
