package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** A frozen pre-change finalizer and explicit join mutations over existing immutable data. */
class FinalizationJoinCloseoutTest {
    static final Path ROOT=TestSupport.root(),OUT=ROOT.resolve(System.getProperty("r14.final.evidence","target/test-output/finalization-join-closeout"));
    static ObjectNode control()throws Exception{return R14ValidationScalingTest.control();}
    static List<JsonNode> candidates(JsonNode b){List<JsonNode> out=new ArrayList<>();for(JsonNode p:FrozenFinalizationValidation.payloads(b))for(String key:List.of("native_candidate_universe","inventory_candidates"))p.path(key).forEach(out::add);return out;}
    static ObjectNode event(JsonNode b,JsonNode candidate){return R14ValidationScalingTest.need(b.path("coverage").path("events"),n->n.path("candidate_id").equals(candidate.path("id")));}
    static ObjectNode mirror(JsonNode b,String kind){return R14ValidationScalingTest.need(b.path("relations"),n->n.path("kind").asText().equals(kind));}
    static ObjectNode family(JsonNode b){return R14ValidationScalingTest.need(b,n->n.path("observed_candidate_ids").size()>0&&n.path("expected_output_fact_ids").size()>0);}
    static JsonNode differentContext(JsonNode b,JsonNode current){return R14ValidationScalingTest.need(b,n->n.path("id").asText().startsWith("context:")&&!n.path("id").equals(current)).path("id");}
    static void validate(JsonNode b,boolean old){if(old)FrozenFinalizationValidation.validate(b);else NativeFinalization.validate(b);}

    @Test void frozenAndCurrentJoinsPreserveBytesWithForcedReload()throws Exception {
        ObjectNode ordinary=control();byte[] bytes=Json.bytes(ordinary);ArrayNode results=Json.arr();
        // A shared current question is legal and must still satisfy both mirror directions.
        try(ExactNodeIndex facts=FrozenFinalizationValidation.definitions(ordinary)){
            for(JsonNode r:ordinary.path("relations"))if(r.has("declared_target"))((ObjectNode)r).set("declared_target",facts.get(r.path("source_occurrence_id").asText()).path("declared_target"));
        }
        assertArrayEquals(bytes,Json.bytes(ordinary));
        for(boolean old:List.of(true,false)){
            ObjectNode copy=ordinary.deepCopy();validate(copy,old);assertArrayEquals(bytes,Json.bytes(copy));
            try(var store=new GraphSpill(ROOT,2,128L<<20)){
                ObjectNode staged=(ObjectNode)store.new Copier().copy(ordinary);int handle=((GraphSpill.Stored)staged).storeId();
                store.flushAndEvict();store.live.clear();staged=(ObjectNode)store.node(handle);
                try(ExactNodeIndex facts=FrozenFinalizationValidation.definitions(staged)){
                    Set<String> active=new HashSet<>();GraphWalk.unique(staged,"control_active",n->FrozenFinalizationValidation.activeDiagnosticsAt(n,active::add));
                    store.flushAndEvict();long writes=store.written,reads=store.read,loads=store.loads,version=store.mutationVersion;int containers=store.containers;
                    Path log=OUT.resolve(old?"frozen-small.tsv":"current-small.tsv");System.setProperty("jsparser.progress.file",log.toString());System.setProperty("jsparser.resources.index_telemetry","1");
                    long start=System.nanoTime();
                    try{if(old)FrozenFinalizationValidation.validate(staged,facts,active);else NativeFinalization.validate(staged,facts,active);}
                    finally{System.clearProperty("jsparser.progress.file");System.clearProperty("jsparser.resources.index_telemetry");}
                    results.add(Json.obj("implementation",old?"frozen":"current","elapsed_ms",(System.nanoTime()-start)/1_000_000,"logical_read_bytes",store.read-reads,"page_loads",store.loads-loads,"validation_write_bytes",store.written-writes,"graph_mutations",store.mutationVersion-version,"graph_allocations",store.containers-containers));
                    assertEquals(version,store.mutationVersion);assertEquals(containers,store.containers);store.flushAndEvict();assertEquals(writes,store.written);assertArrayEquals(bytes,Json.bytes(staged));
                }
                // Successful validation cannot carry a family verdict across later mutation/reload.
                family(staged).set("context_id",differentContext(staged,family(staged).path("context_id")));store.flushAndEvict();
                ObjectNode changed=staged;assertEquals("FINAL_FAMILY_JOIN",assertThrows(IllegalArgumentException.class,()->validate(changed,old)).getMessage());
            }
        }
        Files.write(OUT.resolve("small-join-measurements.json"),Json.bytes(results));
        JsonNode counts=Files.readAllLines(OUT.resolve("current-small.tsv.indexes.jsonl")).stream().map(s->{try{return Json.MAPPER.readTree(s);}catch(Exception e){throw new RuntimeException(e);}}).filter(n->n.has("finalization_joins")).reduce((a,b)->b).orElseThrow().path("finalization_joins");
        assertEquals(165,counts.path("candidate_rows_visited").asInt());assertEquals(165,counts.path("events_checked").asInt());
        assertEquals(238,counts.path("family_output_union_inputs").asInt());assertEquals(72,counts.path("family_rows_checked").asInt());
        assertEquals(15,counts.path("mirror_content_checks").asInt());assertEquals(0,counts.path("family_candidate_refetches").asInt());assertEquals(0,counts.path("mirror_count_relation_refetches").asInt());
    }

    @Test void distinguishingJoinMutationsUseIndependentGraphsAndFrozenHelpers()throws Exception {
        LinkedHashMap<String,Consumer<ObjectNode>> edits=new LinkedHashMap<>();Map<String,String> expected=new HashMap<>();
        edits.put("duplicate-event-occurrence",b->{ArrayNode a=(ArrayNode)b.path("coverage").path("events");a.add(a.get(0));});expected.put("duplicate-event-occurrence","FINAL_CANDIDATE_JOIN");
        edits.put("missing-event",b->((ArrayNode)b.path("coverage").path("events")).remove(0));
        edits.put("duplicate-candidate-occurrence",b->{ArrayNode a=(ArrayNode)R14ValidationScalingTest.need(b,n->n.path("native_candidate_universe").size()>0).path("native_candidate_universe");a.add(a.get(0));});expected.put("duplicate-candidate-occurrence","DUPLICATE_CANDIDATE");
        edits.put("wrong-event-state",b->((ObjectNode)b.path("coverage").path("events").get(0)).put("terminal_state","NOT_ATTEMPTED"));expected.put("wrong-event-state","STALE_FINAL_EVENT");
        edits.put("wrong-event-cause",b->((ObjectNode)b.path("coverage").path("events").get(0)).put("cause_code","WRONG_CAUSE"));expected.put("wrong-event-cause","STALE_FINAL_EVENT");
        edits.put("wrong-event-diagnostics",b->((ArrayNode)b.path("coverage").path("events").get(0).path("diagnostic_ids")).add(b.path("diagnostics").get(0).path("diagnostic_id")));expected.put("wrong-event-diagnostics","STALE_FINAL_EVENT");
        edits.put("wrong-valid-output-association",b->{ObjectNode e=(ObjectNode)b.path("coverage").path("events").get(0);e.set("output_fact_ids",Json.arr(b.path("source_files").get(0).path("id")));});expected.put("wrong-valid-output-association","STALE_FINAL_EVENT");
        edits.put("same-count-wrong-family-candidate",b->{ObjectNode f=family(b);JsonNode different=candidates(b).stream().filter(c->!FrozenFinalizationValidation.strings(f.path("observed_candidate_ids")).contains(c.path("id").asText())).findFirst().orElseThrow();((ArrayNode)f.path("observed_candidate_ids")).set(0,different.path("id"));});expected.put("same-count-wrong-family-candidate","FINAL_FAMILY_JOIN");
        edits.put("same-count-wrong-family-output",b->{ObjectNode f=family(b);JsonNode different=b.path("entities").get(0).path("id");assertFalse(FrozenFinalizationValidation.strings(f.path("expected_output_fact_ids")).contains(different.asText()));((ArrayNode)f.path("expected_output_fact_ids")).set(0,different);});expected.put("same-count-wrong-family-output","FINAL_FAMILY_JOIN");
        edits.put("candidate-valid-other-context",b->{ObjectNode c=(ObjectNode)candidates(b).get(0);c.set("context_id",differentContext(b,c.path("context_id")));});expected.put("candidate-valid-other-context","FINAL_FAMILY_JOIN");
        edits.put("family-valid-other-context",b->{ObjectNode f=family(b);f.set("context_id",differentContext(b,f.path("context_id")));});expected.put("family-valid-other-context","FINAL_FAMILY_JOIN");
        // Keep the record/fact association present so this isolates cardinality rather than a dangling ID.
        edits.put("missing-applicable-mirror",b->mirror(b,"LEXICAL_REFERENCE").put("kind","DECLARES_BINDING"));expected.put("missing-applicable-mirror","MISSING_OR_DUPLICATE_MIRROR");
        edits.put("extra-shared-mirror",b->((ArrayNode)b.path("relations")).add(mirror(b,"LEXICAL_REFERENCE")));expected.put("extra-shared-mirror","MISSING_OR_DUPLICATE_MIRROR");
        edits.put("wrong-valid-mirror-target",b->{ObjectNode m=mirror(b,"LEXICAL_REFERENCE");JsonNode target=R14ValidationScalingTest.need(b.path("entities"),n->n.path("kind").asText().equals("BINDING")&&!n.path("id").equals(m.path("target_reference").path("stable_id"))).path("id");((ObjectNode)m.path("target_reference")).set("stable_id",target);});expected.put("wrong-valid-mirror-target","STALE_RESOLUTION_MIRROR");
        edits.put("wrong-valid-mirror-evidence",b->{ObjectNode m=mirror(b,"LEXICAL_REFERENCE");JsonNode other=R14ValidationScalingTest.need(b,n->n.path("id").asText().startsWith("evidence:")&&!FrozenFinalizationValidation.strings(m.path("evidence_refs")).contains(n.path("id").asText())).path("id");m.set("evidence_refs",Json.arr(other));});expected.put("wrong-valid-mirror-evidence","STALE_RESOLUTION_MIRROR");
        edits.put("stale-mirror-question",b->{ObjectNode q=(ObjectNode)mirror(b,"INVOKES_DECLARED").path("declared_target");q.put("requested",!q.path("requested").asBoolean());});expected.put("stale-mirror-question","STALE_RESOLUTION_MIRROR");
        edits.put("stale-module-completeness",b->R14ValidationScalingTest.need(b,n->n.has("module_resolution")&&n.has("enumeration_completeness")).put("enumeration_completeness","UNENUMERATED"));expected.put("stale-module-completeness","STALE_MODULE_COMPLETENESS");
        ArrayNode results=Json.arr();
        for(var edit:edits.entrySet())for(boolean stored:List.of(false,true)){
            ObjectNode row=Json.obj("mutation",edit.getKey(),"storage",stored?"forced_eviction":"ordinary");
            for(boolean old:List.of(true,false)){
                // Independent mutable input for each implementation; no old verdict is reused.
                ObjectNode b=control();edit.getValue().accept(b);String reason;
                if(stored)try(var store=new GraphSpill(ROOT,2,128L<<20)){
                    ObjectNode staged=(ObjectNode)store.new Copier().copy(b);store.flushAndEvict();store.live.clear();
                    byte[] before=Json.bytes(staged);long writes=store.written,version=store.mutationVersion;
                    reason=assertThrows(IllegalArgumentException.class,()->validate(staged,old),edit.getKey()).getMessage();
                    row.put(old?"frozen_temporary_graph_mutations":"current_graph_mutations",store.mutationVersion-version);
                    // The frozen reject path can copy a temporary expected event into its store.
                    // The repair must reject without those writes; neither may change input bytes.
                    if(!old)assertEquals(version,store.mutationVersion,edit.getKey());
                    store.flushAndEvict();if(!old)assertEquals(writes,store.written,edit.getKey());assertArrayEquals(before,Json.bytes(staged));
                }else reason=assertThrows(IllegalArgumentException.class,()->validate(b,old),edit.getKey()).getMessage();
                if(expected.containsKey(edit.getKey()))assertEquals(expected.get(edit.getKey()),reason,edit.getKey());row.put(old?"frozen_rejection":"current_rejection",reason);
            }
            results.add(row);
        }
        Files.write(OUT.resolve("join-mutation-verdicts.json"),Json.bytes(results));
    }

    static void updateBucket(ObjectNode b,String before,String after){ObjectNode buckets=(ObjectNode)b.path("coverage").path("terminal_buckets");int left=buckets.path(before).asInt()-1;if(left==0)buckets.remove(before);else buckets.put(before,left);buckets.put(after,buckets.path(after).asInt()+1);}
    static ObjectNode uniqueSpanCandidate(ObjectNode b){List<JsonNode> all=candidates(b);return (ObjectNode)all.stream().filter(c->c.has("span")&&!c.path("output_fact_ids").isEmpty()&&event(b,c).path("terminal_state").asText().equals("EMITTED")&&all.stream().filter(x->x.path("span").equals(c.path("span"))).count()==1).findFirst().orElseThrow();}
    static void bothPure(ObjectNode b)throws Exception{byte[] before=Json.bytes(b);for(boolean old:List.of(true,false)){ObjectNode copy=b.deepCopy();validate(copy,old);assertArrayEquals(before,Json.bytes(copy));}}
    @Test void explicitEmptyLossAndSourceBoundUnsupportedCauseRemainExact()throws Exception {
        ObjectNode loss=control(),c=uniqueSpanCandidate(loss),e=event(loss,c);List<String> removed=FrozenFinalizationValidation.strings(c.path("output_fact_ids"));
        for(String id:removed)assertEquals(1,candidates(loss).stream().filter(x->FrozenFinalizationValidation.strings(x.path("output_fact_ids")).contains(id)).count());
        c.set("output_fact_ids",Json.arr());e.set("output_fact_ids",Json.arr());e.put("terminal_state","DROPPED_EXPLICIT").put("cause_code","EXPLICIT_CONTROL_SOURCE_LOSS");updateBucket(loss,"EMITTED","DROPPED_EXPLICIT");
        for(JsonNode p:FrozenFinalizationValidation.payloads(loss))for(JsonNode f:p.path("coverage_families"))if(FrozenFinalizationValidation.strings(f.path("observed_candidate_ids")).contains(c.path("id").asText()))Json.removeIf((ArrayNode)f.path("expected_output_fact_ids"),n->removed.contains(n.asText()));
        bothPure(loss);assertEquals("DROPPED_EXPLICIT",event(loss,c).path("terminal_state").asText());

        ObjectNode unsupported=control(),candidate=uniqueSpanCandidate(unsupported),current=event(unsupported,candidate);
        ObjectNode diagnostic=unsupported.path("diagnostics").get(0).deepCopy();diagnostic.put("diagnostic_id","diagnostic:"+"0".repeat(64)).put("code","JS-UNSUPPORTED-SURFACE");diagnostic.set("location",candidate.path("span").deepCopy());diagnostic.set("context_id",candidate.path("context_id"));((ArrayNode)unsupported.path("diagnostics")).add(diagnostic);
        current.put("terminal_state","EMITTED_PARTIAL").put("cause_code","UNSUPPORTED_NATIVE_SURFACE");current.set("diagnostic_ids",Json.arr(diagnostic.path("diagnostic_id")));updateBucket(unsupported,"EMITTED","EMITTED_PARTIAL");bothPure(unsupported);
        // Same coordinates in a different real source file must not supply this cause.
        JsonNode other=R14ValidationScalingTest.need(unsupported.path("source_files"),n->!n.path("id").equals(candidate.path("file_id"))).path("id");((ObjectNode)diagnostic.path("location")).set("file_id",other);
        for(boolean old:List.of(true,false)){ObjectNode copy=unsupported.deepCopy();assertEquals("STALE_FINAL_EVENT",assertThrows(IllegalArgumentException.class,()->validate(copy,old)).getMessage());}
        Files.write(OUT.resolve("explicit-positive-controls.json"),Json.bytes(Json.obj("empty_output_loss_preserved",true,"source_bound_unsupported_cause_accepted",true,"same_coordinates_wrong_file_rejected",true,"old_new_bytes_unchanged",true)));
    }
}
