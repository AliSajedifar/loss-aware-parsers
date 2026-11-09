package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.jsparser.identity.Keys;

/** Reconciles effects of final static resolution against the independent candidate universe. */
public final class NativeFinalization {
    private NativeFinalization() {}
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
        // Index the smaller events, then consume candidates once in source order.
        // All summaries belong to this read-only invocation; refresh uses its original path.
        JoinWork work=new JoinWork();JsonNode coverage=b.path("coverage");
        Map<List<JsonNode>,FamilySets> families=new HashMap<>();
        try(ExactNodeIndex events=new ExactNodeIndex();ExactNodeIndex candidates=new ExactNodeIndex();MirrorCounts mirrors=new MirrorCounts()){
        ObjectNode actualBuckets=JsonNodeFactory.instance.objectNode();
        for(JsonNode event:WorkProgress.completedRows(coverage.path("events"))){
            if(events.putIfAbsent(event.path("candidate_id").asText(),event)!=null)throw new IllegalArgumentException("FINAL_CANDIDATE_JOIN");
            String state=event.path("terminal_state").asText();actualBuckets.put(state,actualBuckets.path(state).asInt()+1);work.eventsIndexed++;
        }
        Map<String,List<JsonNode>> unsupported=unsupportedBySpan(b.path("diagnostics"));
        for(JsonNode p:payloads(b))for(String key:List.of("native_candidate_universe","inventory_candidates"))for(JsonNode c:WorkProgress.completedRows(p.path(key))){
            String id=c.path("id").asText();
            if(candidates.putIfAbsent(id,BooleanNode.TRUE)!=null)throw new IllegalArgumentException("DUPLICATE_CANDIDATE");
            work.candidatesVisited++;
            FamilySets family=families.computeIfAbsent(List.of(c.path("file_id"),c.path("context_id"),c.path("family")),ignored->new FamilySets());
            family.observed.addKey(id);work.familyMemberships++;
            for(JsonNode output:c.path("output_fact_ids")){family.outputs.addKey(output.asText());work.familyOutputInputs++;}
            JsonNode event=events.get(id);if(event==null)throw new IllegalArgumentException("FINAL_CANDIDATE_JOIN");
            if(!matchesEvent(c,event,facts,unsupported))throw new IllegalArgumentException("STALE_FINAL_EVENT");
            work.eventsChecked++;
        }
        IndexTelemetry.record("validation_candidates_live",null,null,candidates);
        if(events.size()!=candidates.size()||coverage.path("observed_candidates").asInt()!=candidates.size()||coverage.path("terminal_candidates").asInt()!=events.size()||!coverage.path("terminal_buckets").equals(actualBuckets))throw new IllegalArgumentException("FINAL_COVERAGE_COUNTS");
        try(FamilySets empty=new FamilySets()){
        for(JsonNode p:payloads(b))for(JsonNode family:WorkProgress.completedRows(p.path("coverage_families"))) {
            FamilySets expected=families.getOrDefault(List.of(p.path("source_file_id"),family.path("context_id"),family.path("family")),empty);
            if(!expected.observed.matchesSortedKeys(family.path("observed_candidate_ids"))||!expected.outputs.matchesSortedKeys(family.path("expected_output_fact_ids")))throw new IllegalArgumentException("FINAL_FAMILY_JOIN");
            work.familyRowsChecked++;
        }
        }
        Set<String> active=activeDiagnostics;if(active==null){active=new HashSet<>();collectActive(b,active);}
        for(JsonNode d:WorkProgress.completedRows(b.path("diagnostics")))if(d.path("code").asText().equals("JS-STATIC-TARGET-UNKNOWN")&&!active.contains(d.path("diagnostic_id").asText()))throw new IllegalArgumentException("STALE_RESOLUTION_DIAGNOSTIC");
        // Reverse content checks and forward cardinality summaries share one relation pass.
        for(JsonNode r:WorkProgress.completedRows(b.path("relations"))){
            work.relationsVisited++;if(!r.has("source_occurrence_id"))continue;
            String source=r.path("source_occurrence_id").asText(),kind=r.path("kind").asText();int slot=mirrorSlot(kind);
            if(slot>=0){mirrors.add(source,slot);work.mirrorsCounted++;}
            if(NativeResolver.MIRROR_KINDS.contains(kind)&&!Set.of("DECLARES_BINDING","DECLARES_FIELD").contains(kind)){
                JsonNode fact=facts.get(source);String field=switch(kind){case "INVOKES_DECLARED"->"declared_target";case "MODULE_REFERENCE"->"module_resolution";default->"resolution";};
                JsonNode q=fact.path(field);if(!q.path("status").asText().startsWith("RESOLVED_")||!r.path("target_reference").equals(q.path("target"))||!r.path("evidence_refs").equals(q.path("evidence_refs"))||r.has("declared_target")&&!r.path("declared_target").equals(q))throw new IllegalArgumentException("STALE_RESOLUTION_MIRROR");
                work.mirrorContentsChecked++;
            }
        }
        for(JsonNode p:payloads(b)) {
            for(JsonNode f:WorkProgress.completedRows(p.path("references"))){checkMirror(mirrors,f,"resolution",0);work.mirrorSourcesChecked++;}
            for(JsonNode f:WorkProgress.completedRows(p.path("module_occurrences"))) {
                checkMirror(mirrors,f,"module_resolution",1);work.mirrorSourcesChecked++;
                if(!f.path("enumeration_completeness").equals(f.path("module_resolution").path("candidate_completeness")))throw new IllegalArgumentException("STALE_MODULE_COMPLETENESS");
            }
        }
        for(JsonNode f:WorkProgress.completedRows(b.path("invocation_sites"))){checkMirror(mirrors,f,"declared_target",2);work.mirrorSourcesChecked++;}
        if("1".equals(System.getProperty("jsparser.resources.index_telemetry"))){
            work.familyGroups=families.size();for(FamilySets family:families.values()){work.familyOutputKeys+=family.outputs.size();work.summaryBytes+=family.observed.metrics().path("primitive_capacity_bytes").asLong()+family.outputs.metrics().path("primitive_capacity_bytes").asLong();}
            work.summaryBytes+=events.metrics().path("primitive_capacity_bytes").asLong()+candidates.metrics().path("primitive_capacity_bytes").asLong()+mirrors.keys.metrics().path("primitive_capacity_bytes").asLong()+mirrors.blocks.size()*1024L*3*4;
            IndexTelemetry.finalization(work.json(facts.size()));
        }
        }finally{for(FamilySets family:families.values())family.close();}
        progress.complete();
        }
    }
    private static Map<String,List<JsonNode>> mirrorsBySource(JsonNode b){Map<String,List<JsonNode>> index=new HashMap<>();for(JsonNode r:b.path("relations"))if(r.has("source_occurrence_id"))index.computeIfAbsent(r.path("source_occurrence_id").asText(),ignored->new NodeHandles()).add(r);return index;}
    private static void checkMirror(MirrorCounts mirrors,JsonNode fact,String field,int kind) {
        int count=mirrors.get(fact.path("id").asText(),kind);
        if(count!=(fact.path(field).path("status").asText().startsWith("RESOLVED_")?1:0))throw new IllegalArgumentException("MISSING_OR_DUPLICATE_MIRROR");
    }
    private static int mirrorSlot(String kind){return switch(kind){case "LEXICAL_REFERENCE"->0;case "MODULE_REFERENCE"->1;case "INVOKES_DECLARED"->2;default->-1;};}
    /** Same predicate as current.equals(expectedEventIndexed(...)), without copying a
     * rejected stored event through its graph-backed factory. Refresh still materializes
     * its expected event through the original helper above.
     */
    private static boolean matchesEvent(JsonNode candidate,JsonNode current,Map<String,JsonNode> facts,Map<String,List<JsonNode>> diagnostics){
        JsonNode outputs=candidate.path("output_fact_ids"),actualOutputs=current.path("output_fact_ids");
        boolean sameOutputs=sameStrings(actualOutputs,outputs);
        if(outputs.isEmpty())return sameOutputs||current.has("output_fact_ids")&&actualOutputs.equals(outputs);
        EventState expected=new EventState();
        for(JsonNode id:outputs){
            JsonNode fact=facts.get(id.asText());if(fact==null||!fact.has("id"))throw new IllegalArgumentException("CANDIDATE_MISSING_FACT");
            for(String field:QUESTIONS)expected.observe(fact.path(field));
            for(JsonNode binding:fact.path("bindings"))expected.observe(binding.path("target"));
        }
        if(candidate.has("span"))for(JsonNode d:diagnostics.getOrDefault(Json.canonical(candidate.path("span")),List.of())){
            expected.partial=true;expected.causes.add(d.path("diagnostic_id").asText());
        }
        String state=expected.unresolved?"EMITTED_UNRESOLVED":expected.partial?"EMITTED_PARTIAL":"EMITTED";
        String cause=expected.unresolved||expected.recovered?"STATIC_RESOLUTION_INCOMPLETE":expected.partial?"UNSUPPORTED_NATIVE_SURFACE":null;
        // Keep the old fast-path textual comparison, including its pre-schema behavior.
        if(current.path("terminal_state").asText().equals(state)&&Objects.equals(cause,current.has("cause_code")?current.path("cause_code").asText():null)&&sameOutputs&&sameCauses(current.path("diagnostic_ids"),expected.causes,false))return true;
        // Otherwise the old helper copied current and replaced precisely these fields.
        // Compare them exactly; all untouched fields compare equal to their deep copies.
        return current.path("terminal_state").equals(TextNode.valueOf(state))&&current.has("output_fact_ids")&&actualOutputs.equals(outputs)
            &&current.path("diagnostic_ids").isArray()&&sameCauses(current.path("diagnostic_ids"),expected.causes,true)
            &&(cause==null?!current.has("cause_code"):current.path("cause_code").equals(TextNode.valueOf(cause)));
    }
    private static boolean sameCauses(JsonNode actual,SortedSet<String> expected,boolean exact){
        if(actual.size()!=expected.size())return false;Iterator<String> values=expected.iterator();
        for(JsonNode value:actual)if(exact&&!value.isTextual()||!value.asText().equals(values.next()))return false;
        return true;
    }
    private static final class EventState {
        final TreeSet<String> causes=new TreeSet<>();boolean unresolved,partial,recovered;
        void observe(JsonNode question){
            String status=question.path("status").asText();
            if(Set.of("UNRESOLVED","AMBIGUOUS","NOT_ATTEMPTED","FAILED").contains(status)){unresolved=true;for(JsonNode id:question.path("diagnostic_ids"))causes.add(id.asText());}
            if(status.equals("RECOVERED_PARTIAL")){partial=true;recovered=true;for(JsonNode id:question.path("diagnostic_ids"))causes.add(id.asText());}
        }
    }
    private static final class FamilySets implements AutoCloseable {
        final ExactNodeIndex observed=new ExactNodeIndex(),outputs=new ExactNodeIndex();
        public void close(){observed.close();outputs.close();}
    }
    private static final class MirrorCounts implements AutoCloseable {
        final ExactNodeIndex keys=new ExactNodeIndex();final List<int[]> blocks=new ArrayList<>();
        void add(String source,int kind){int ordinal=keys.ordinal(source);if(ordinal<0){ordinal=keys.size();keys.addKey(source);if(ordinal%1024==0)blocks.add(new int[1024*3]);}blocks.get(ordinal/1024)[ordinal%1024*3+kind]++;}
        int get(String source,int kind){int ordinal=keys.ordinal(source);return ordinal<0?0:blocks.get(ordinal/1024)[ordinal%1024*3+kind];}
        public void close(){keys.close();blocks.clear();}
    }
    private static final class JoinWork {
        long eventsIndexed,eventsChecked,candidatesVisited,familyMemberships,familyOutputInputs,familyOutputKeys,familyRowsChecked,familyGroups,relationsVisited,mirrorsCounted,mirrorContentsChecked,mirrorSourcesChecked,summaryBytes;
        ObjectNode json(int definitions){ObjectNode n=JsonNodeFactory.instance.objectNode();
            n.put("events_indexed",eventsIndexed).put("events_checked",eventsChecked).put("candidate_rows_visited",candidatesVisited)
                .put("family_memberships",familyMemberships).put("family_output_union_inputs",familyOutputInputs).put("family_output_union_keys",familyOutputKeys)
                .put("family_rows_checked",familyRowsChecked).put("family_groups",familyGroups).put("family_candidate_refetches",0)
                .put("relation_rows_visited",relationsVisited).put("mirrors_counted",mirrorsCounted).put("mirror_content_checks",mirrorContentsChecked)
                .put("mirror_source_cardinality_checks",mirrorSourcesChecked).put("mirror_count_relation_refetches",0)
                .put("definition_index_entries",definitions).put("summary_primitive_capacity_bytes",summaryBytes).put("verdicts_reused_across_invocations",0);
            return n;
        }
    }
}
