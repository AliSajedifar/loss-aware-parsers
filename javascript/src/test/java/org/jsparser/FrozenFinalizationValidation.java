package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.jsparser.identity.Keys;

/** Reconciles effects of final static resolution against the independent candidate universe. */
public final class FrozenFinalizationValidation {
    private FrozenFinalizationValidation() {}
    private static final List<String> QUESTIONS=List.of("resolution","declared_target","module_resolution","loader_resolution","receiver_resolution","initializer_resolution");
    static List<ObjectNode> payloads(JsonNode b){List<ObjectNode> out=new ArrayList<>();for(JsonNode e:b.path("extensions"))out.add((ObjectNode)e.path("payload"));return out;}
    static ExactNodeIndex definitions(JsonNode b){ExactNodeIndex out=new ExactNodeIndex();GraphWalk.unique(b,"finalization_definition_index",n->{if(n.isObject()&&n.has("id")){String id=n.path("id").asText();if(out.putIfAbsent(id,n)!=null)throw new IllegalArgumentException("DUPLICATE_PUBLIC_ID:"+id);}});IndexTelemetry.record("public_definition_index_live",out,null,null);return out;}
    // Preserve source traversal locality for cold pages; canonical arrays are sorted separately.
    static ExactNodeIndex candidates(JsonNode b){ExactNodeIndex out=new ExactNodeIndex();try(var progress=WorkProgress.begin("candidate_index",-1)){for(JsonNode p:payloads(b))for(String key:List.of("native_candidate_universe","inventory_candidates"))for(JsonNode c:p.path(key)){if(out.put(c.path("id").asText(),c)!=null)throw new IllegalArgumentException("DUPLICATE_CANDIDATE");progress.add(1);}progress.complete();}IndexTelemetry.record("candidate_index_live",null,null,out);return out;}
    static List<String> strings(JsonNode a){List<String> out=new ArrayList<>();for(JsonNode n:a)out.add(n.asText());return out;}
    static ObjectNode expectedEvent(JsonNode candidate,JsonNode current,Map<String,JsonNode> facts,JsonNode diagnostics) {
        return expectedEventIndexed(candidate,current,facts,unsupportedBySpan(diagnostics));
    }
    private static Map<String,List<JsonNode>> unsupportedBySpan(JsonNode diagnostics) {
        Map<String,List<JsonNode>> index=new HashMap<>();for(JsonNode d:diagnostics)if(d.path("code").asText().equals("JS-UNSUPPORTED-SURFACE"))index.computeIfAbsent(Json.canonical(d.path("location")),ignored->new NodeHandles()).add(d);return index;
    }
    private static ObjectNode expectedEventIndexed(JsonNode candidate,JsonNode current,Map<String,JsonNode> facts,Map<String,List<JsonNode>> diagnostics) {
        if(candidate.path("output_fact_ids").isEmpty()){if(sameStrings(current.path("output_fact_ids"),candidate.path("output_fact_ids")))return (ObjectNode)current;ObjectNode expected=current.deepCopy();expected.set("output_fact_ids",candidate.path("output_fact_ids").deepCopy());return expected;} // Explicit source-observed loss remains a loss.
        TreeSet<String> causes=new TreeSet<>();boolean unresolved=false,partial=false,recovered=false;
        for(JsonNode id:candidate.path("output_fact_ids")) {
            JsonNode fact=facts.get(id.asText());if(fact==null||!fact.has("id"))throw new IllegalArgumentException("CANDIDATE_MISSING_FACT");
            List<JsonNode> questions=new ArrayList<>();for(String field:QUESTIONS)questions.add(fact.path(field));for(JsonNode binding:fact.path("bindings"))questions.add(binding.path("target"));
            for(JsonNode q:questions) {
                if(Set.of("UNRESOLVED","AMBIGUOUS","NOT_ATTEMPTED","FAILED").contains(q.path("status").asText())) {
                    unresolved=true;causes.addAll(strings(q.path("diagnostic_ids")));
                }
                if(q.path("status").asText().equals("RECOVERED_PARTIAL")){partial=true;recovered=true;causes.addAll(strings(q.path("diagnostic_ids")));}
            }
        }
        for(JsonNode d:diagnostics.getOrDefault(candidate.has("span")?Json.canonical(candidate.path("span")):"",List.of()))if(candidate.has("span")) {
            partial=true;causes.add(d.path("diagnostic_id").asText());
        }
        String state=unresolved?"EMITTED_UNRESOLVED":partial?"EMITTED_PARTIAL":"EMITTED";
        String cause=unresolved||recovered?"STATIC_RESOLUTION_INCOMPLETE":partial?"UNSUPPORTED_NATIVE_SURFACE":null;
        if(current.path("terminal_state").asText().equals(state)&&Objects.equals(cause,current.has("cause_code")?current.path("cause_code").asText():null)&&sameStrings(current.path("output_fact_ids"),candidate.path("output_fact_ids"))&&strings(current.path("diagnostic_ids")).equals(new ArrayList<>(causes)))return (ObjectNode)current;
        ObjectNode expected=current.deepCopy();expected.set("output_fact_ids",candidate.path("output_fact_ids").deepCopy());
        expected.put("terminal_state",unresolved?"EMITTED_UNRESOLVED":partial?"EMITTED_PARTIAL":"EMITTED");expected.set("diagnostic_ids",Json.node(causes));expected.remove("cause_code");
        if(unresolved||recovered)expected.put("cause_code","STATIC_RESOLUTION_INCOMPLETE");else if(partial)expected.put("cause_code","UNSUPPORTED_NATIVE_SURFACE");
        return expected;
    }
    public static void refresh(ObjectNode b) {
        refresh(b,true);
    }
    // Only for DevelopmentAnalysis: resolution already refreshed mirrors, and the intervening
    // coverage/process-accounting changes do not modify source occurrences or resolutions.
    static void refreshAfterUnchangedResolution(ObjectNode b){refresh(b,false);}
    private static void refresh(ObjectNode b,boolean rebuildMirrors) {
        try(var progress=WorkProgress.begin("finalization_refresh",-1)){
        List<ObjectNode> payloads=payloads(b);ObjectNode catalog=payloads.stream().filter(p->p.path("payload_kind").asText().equals("CONTEXT_CATALOG")).findFirst().orElseThrow();
        Set<String> priorMirrors=new HashSet<>();for(JsonNode r:b.path("relations"))if(r.has("source_occurrence_id")&&NativeResolver.MIRROR_KINDS.contains(r.path("kind").asText()))priorMirrors.add(r.path("id").asText());
        if(rebuildMirrors)new NativeResolver(b,catalog,payloads,new Keys()).refreshMirrors();
        Set<String> active=new HashSet<>();collectActive(b,active);
        Set<String> stale=new HashSet<>();for(JsonNode d:b.path("diagnostics"))if(d.path("code").asText().equals("JS-STATIC-TARGET-UNKNOWN")&&!active.contains(d.path("diagnostic_id").asText()))stale.add(d.path("diagnostic_id").asText());
        Json.removeIf((ArrayNode)b.path("diagnostics"),d->stale.contains(d.path("diagnostic_id").asText()));removeDiagnosticRefs(b,stale);
        try(ExactNodeIndex candidates=candidates(b)){
        Map<String,List<JsonNode>> mirrors=mirrorsBySource(b);
        for(JsonNode c:candidates.values()) {
            TreeSet<String> outputs=new TreeSet<>(strings(c.path("output_fact_ids")));outputs.removeAll(priorMirrors);
            for(String source:List.copyOf(outputs))for(JsonNode r:mirrors.getOrDefault(source,List.of()))outputs.add(r.path("id").asText());
            setStrings((ObjectNode)c,"output_fact_ids",outputs);progress.add(1);
        }
        try(ExactNodeIndex facts=definitions(b)){ObjectNode coverage=(ObjectNode)b.path("coverage");ArrayNode events=(ArrayNode)coverage.path("events");
        IndexTelemetry.record("refresh_indexes_live",facts,null,candidates);
        Map<String,List<JsonNode>> unsupported=unsupportedBySpan(b.path("diagnostics"));
        for(int i=0;i<events.size();i++){JsonNode e=events.get(i),c=candidates.get(e.path("candidate_id").asText());if(c==null)throw new IllegalArgumentException("EVENT_WITHOUT_CANDIDATE");ObjectNode expected=expectedEventIndexed(c,e,facts,unsupported);if(expected!=e)events.set(i,expected);progress.add(1);}
        for(JsonNode p:payloads)for(JsonNode f:p.path("coverage_families")) {
            try(ExactNodeIndex expected=new ExactNodeIndex()){for(JsonNode id:f.path("observed_candidate_ids")){JsonNode c=candidates.get(id.asText());if(c==null)throw new IllegalArgumentException("FAMILY_UNKNOWN_CANDIDATE");for(JsonNode fact:c.path("output_fact_ids"))expected.addKey(fact.asText());}
            setSortedKeys((ObjectNode)f,"expected_output_fact_ids",expected);}progress.add(1);
        }
        coverage.put("observed_candidates",candidates.size());coverage.put("terminal_candidates",events.size());ObjectNode counts=buckets(events);if(!coverage.path("terminal_buckets").equals(counts))coverage.set("terminal_buckets",counts);
        ProcessAccounting.refreshMode(b);
        IndexTelemetry.record("refresh_indexes_consumed",facts,null,candidates);
        }}progress.complete();
        }
    }
    static boolean sameStrings(JsonNode a,JsonNode b){if(a.size()!=b.size())return false;Iterator<JsonNode> x=a.iterator(),y=b.iterator();while(x.hasNext())if(!GraphSpill.sameValue(x.next(),y.next()))return false;return true;}
    static void setStrings(ObjectNode row,String field,Collection<String> values){if(strings(row.path(field)).equals(new ArrayList<>(values)))return;row.set(field,Json.node(values));}
    static void setSortedKeys(ObjectNode row,String field,ExactNodeIndex values){int[] order=values.sortedOrdinals();if(values.matchesSortedKeys(row.path(field),order))return;ArrayNode array=Json.arr();for(int ordinal:order)array.add(values.keyAt(ordinal));row.set(field,array);}
    static void activeDiagnosticsAt(JsonNode n,java.util.function.Consumer<String> add){if(n.isObject()){for(String f:QUESTIONS)for(JsonNode id:n.path(f).path("diagnostic_ids"))add.accept(id.asText());if(n.has("target")&&n.has("ordinal"))for(JsonNode id:n.path("target").path("diagnostic_ids"))add.accept(id.asText());}}
    private static void collectActive(JsonNode root,Set<String> ids){GraphWalk.unique(root,"finalization_active_diagnostics",n->activeDiagnosticsAt(n,ids::add));}
    private static void removeDiagnosticRefs(JsonNode root,Set<String> stale){if(stale.isEmpty())return;GraphWalk.unique(root,"finalization_remove_diagnostics",n->{if(n.isObject()&&n.path("diagnostic_ids").isArray())Json.removeIf((ArrayNode)n.path("diagnostic_ids"),id->stale.contains(id.asText()));});}
    static ObjectNode buckets(JsonNode events){ObjectNode out=JsonNodeFactory.instance.objectNode();for(JsonNode e:events){String state=e.path("terminal_state").asText();out.put(state,out.path(state).asInt()+1);}return out;}
    public static void validate(JsonNode b) {try(ExactNodeIndex facts=definitions(b)){validate(b,facts);}}
    static void validate(JsonNode b,Map<String,JsonNode> facts) {
        validate(b,facts,null);
    }
    // The supplied set belongs only to this immutable validateCore invocation.
    static void validate(JsonNode b,Map<String,JsonNode> facts,Set<String> activeDiagnostics) {
        try(var progress=WorkProgress.begin("finalization_validate",-1)){
        try(ExactNodeIndex candidates=candidates(b)){BitSet seen=new BitSet();JsonNode coverage=b.path("coverage");
        IndexTelemetry.record("validation_candidates_live",null,null,candidates);
        Map<String,List<JsonNode>> unsupported=unsupportedBySpan(b.path("diagnostics"));
        Map<String,List<JsonNode>> mirrors=mirrorsBySource(b);
        Map<List<JsonNode>,List<JsonNode>> families=new HashMap<>();
        for(JsonNode c:candidates.values())families.computeIfAbsent(List.of(c.path("file_id"),c.path("context_id"),c.path("family")),ignored->new NodeHandles()).add(c);
        for(JsonNode e:coverage.path("events")) {
            String id=e.path("candidate_id").asText();JsonNode c=candidates.get(id);
            int ordinal=candidates.ordinal(id);if(c==null||seen.get(ordinal))throw new IllegalArgumentException("FINAL_CANDIDATE_JOIN");seen.set(ordinal);
            if(!e.equals(expectedEventIndexed(c,e,facts,unsupported)))throw new IllegalArgumentException("STALE_FINAL_EVENT");progress.add(1);
        }
        if(seen.cardinality()!=candidates.size()||coverage.path("observed_candidates").asInt()!=candidates.size()||coverage.path("terminal_candidates").asInt()!=seen.cardinality()||!coverage.path("terminal_buckets").equals(buckets(coverage.path("events"))))throw new IllegalArgumentException("FINAL_COVERAGE_COUNTS");
        for(JsonNode p:payloads(b))for(JsonNode family:p.path("coverage_families")) {
            try(ExactNodeIndex observed=new ExactNodeIndex();ExactNodeIndex outputs=new ExactNodeIndex()){
            for(JsonNode c:families.getOrDefault(List.of(p.path("source_file_id"),family.path("context_id"),family.path("family")),List.of())){observed.addKey(c.path("id").asText());for(JsonNode id:c.path("output_fact_ids"))outputs.addKey(id.asText());}
            if(!observed.matchesSortedKeys(family.path("observed_candidate_ids"))||!outputs.matchesSortedKeys(family.path("expected_output_fact_ids")))throw new IllegalArgumentException("FINAL_FAMILY_JOIN");}
        }
        Set<String> active=activeDiagnostics;if(active==null){active=new HashSet<>();collectActive(b,active);}
        for(JsonNode d:b.path("diagnostics"))if(d.path("code").asText().equals("JS-STATIC-TARGET-UNKNOWN")&&!active.contains(d.path("diagnostic_id").asText()))throw new IllegalArgumentException("STALE_RESOLUTION_DIAGNOSTIC");
        for(JsonNode r:b.path("relations"))if(r.has("source_occurrence_id")&&NativeResolver.MIRROR_KINDS.contains(r.path("kind").asText())&&!Set.of("DECLARES_BINDING","DECLARES_FIELD").contains(r.path("kind").asText())) {
            JsonNode fact=facts.get(r.path("source_occurrence_id").asText());String field=switch(r.path("kind").asText()){case "INVOKES_DECLARED"->"declared_target";case "MODULE_REFERENCE"->"module_resolution";default->"resolution";};
            JsonNode q=fact.path(field);if(!q.path("status").asText().startsWith("RESOLVED_")||!r.path("target_reference").equals(q.path("target"))||!r.path("evidence_refs").equals(q.path("evidence_refs"))||r.has("declared_target")&&!r.path("declared_target").equals(q))throw new IllegalArgumentException("STALE_RESOLUTION_MIRROR");
        }
        for(JsonNode p:payloads(b)) {
            for(JsonNode f:p.path("references"))checkMirror(mirrors,f,"resolution","LEXICAL_REFERENCE");
            for(JsonNode f:p.path("module_occurrences")) {
                checkMirror(mirrors,f,"module_resolution","MODULE_REFERENCE");
                if(!f.path("enumeration_completeness").equals(f.path("module_resolution").path("candidate_completeness")))throw new IllegalArgumentException("STALE_MODULE_COMPLETENESS");
            }
        }
        for(JsonNode f:b.path("invocation_sites"))checkMirror(mirrors,f,"declared_target","INVOKES_DECLARED");
        }progress.complete();
        }
    }
    private static Map<String,List<JsonNode>> mirrorsBySource(JsonNode b){Map<String,List<JsonNode>> index=new HashMap<>();for(JsonNode r:b.path("relations"))if(r.has("source_occurrence_id"))index.computeIfAbsent(r.path("source_occurrence_id").asText(),ignored->new NodeHandles()).add(r);return index;}
    private static void checkMirror(Map<String,List<JsonNode>> mirrors,JsonNode fact,String field,String kind) {
        int count=0;for(JsonNode r:mirrors.getOrDefault(fact.path("id").asText(),List.of()))if(r.path("kind").asText().equals(kind))count++;
        if(count!=(fact.path(field).path("status").asText().startsWith("RESOLVED_")?1:0))throw new IllegalArgumentException("MISSING_OR_DUPLICATE_MIRROR");
    }
}
