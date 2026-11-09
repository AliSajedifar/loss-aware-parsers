package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.networknt.schema.*;
import java.io.*;
import java.util.*;
import java.util.function.UnaryOperator;
import org.jsparser.common.Hashing;
import org.jsparser.identity.Keys;

/** One checked core, one explicit accounting transition. No persisted or boolean validation cache. */
final class CheckedContinuation {
    private CheckedContinuation(){}
    static final class Result {
        private final ObjectNode graph;
        private final Json.Written bytes;
        private final String schema,validator;
        private Result(ObjectNode graph,Json.Written bytes,JsonNode schema){this.graph=graph;this.bytes=bytes;this.schema=Keys.hash(schema);this.validator=ProcessAccounting.catalog(graph).path("implementation_configuration").path("host_binding").asText();}
        void check(ObjectNode current,Json.Written actual,JsonNode currentSchema,String host){
            if(current!=graph||!bytes.equals(actual)||!schema.equals(Keys.hash(currentSchema))||!validator.equals(host))throw new IllegalArgumentException("CHECKED_CONTINUATION_STALE_BYTES_OR_DEPENDENCIES");
        }
    }
    static Json.Written digest(JsonNode graph,UnaryOperator<JsonNode> projection,String phase){
        var hash=Hashing.digest();long[] bytes={0};
        try(var progress=WorkProgress.begin(phase,-1)){
            Json.WRITER.writeTo(graph,new OutputStream(){
                public void write(int v){hash.update((byte)v);bytes[0]++;progress.add(1);}
                public void write(byte[] b,int o,int n){hash.update(b,o,n);bytes[0]+=n;progress.add(n);}
            },projection);progress.complete();
        }
        return new Json.Written(bytes[0],HexFormat.of().formatHex(hash.digest()));
    }
    static Result validateAndComplete(ObjectNode b,JsonNode schema,ProcessAccounting accounting,Json.Written frozen,ProjectInventory inventory,ArrayNode metrics)throws Exception {
        JsonNodeFactory previous=Json.MAPPER.getNodeFactory();Json.MAPPER.setNodeFactory(JsonNodeFactory.instance);
        try {
            long start=System.nanoTime();
            if(inventory!=null)ProjectValidation.validate(b,inventory);
            metrics.add(Json.obj("phase","project_validation","elapsed_ns",System.nanoTime()-start,"applicable",inventory!=null));
            Plan plan=new Plan(b,accounting,schema);
            Json.Written base=frozen==null?digest(b,UnaryOperator.identity(),"continuation_base_binding"):frozen;
            start=System.nanoTime();NativeValidation.validateCore(b,schema,plan::checkBaseIds);
            metrics.add(Json.obj("phase","internal_native_validation","elapsed_ns",System.nanoTime()-start,"core_invocations",1));
            start=System.nanoTime();
            try(var progress=WorkProgress.begin("process_accounting_transition",-1)){
                accounting.complete(b,(ObjectNode)ProcessAccounting.catalog(b));progress.complete();
            }
            metrics.add(Json.obj("phase","process_accounting_finalization","elapsed_ns",System.nanoTime()-start));
            start=System.nanoTime();Result result=plan.finish(base);
            metrics.add(Json.obj("phase","checked_accounting_validation","elapsed_ns",System.nanoTime()-start,"deep_validation_invocations",0,"accounting_records_added",plan.evidence.size(),"checked_base_sha256",base.sha256(),"schema_sha256",plan.schemaBinding,"validator_binding",result.validator,"base_projection_bytes",base.bytes(),"final_binding_bytes",result.bytes.bytes(),"canonical_binding_passes",2,"physical_disk_bytes","NOT_MEASURED"));
            return result;
        }finally{Json.MAPPER.setNodeFactory(previous);}
    }
    private record StoredKey(GraphSpill store,int id){}
    private static final class IdentityKey {
        final JsonNode node;IdentityKey(JsonNode n){node=n;}
        public int hashCode(){return System.identityHashCode(node);}
        public boolean equals(Object other){return other instanceof IdentityKey k&&node==k.node;}
    }
    private static Object key(JsonNode n){return n instanceof GraphSpill.Stored s?new StoredKey(s.store(),s.storeId()):new IdentityKey(n);}
    private static ObjectNode shallow(JsonNode n){ObjectNode copy=JsonNodeFactory.instance.objectNode();n.fields().forEachRemaining(e->copy.set(e.getKey(),e.getValue()));return copy;}
    /** Bounded iterator view. No copy of the million-row base arrays or graph index. */
    private static ArrayNode without(JsonNode array,Set<String> ids,String field){
        return new ArrayNode(JsonNodeFactory.instance){
            @Override public Iterator<JsonNode> elements(){
                return new Iterator<>(){
                    final Iterator<JsonNode> input=array.iterator();JsonNode next;
                    public boolean hasNext(){while(next==null&&input.hasNext()){JsonNode n=input.next();if(!ids.contains(n.path(field).asText()))next=n;}return next!=null;}
                    public JsonNode next(){if(!hasNext())throw new NoSuchElementException();JsonNode n=next;next=null;return n;}
                };
            }
            @Override public Iterator<JsonNode> values(){return elements();}
        };
    }
    /** Package-private only for mutation controls. Creating a plan never grants a validation result. */
    static final class Plan {
        final ObjectNode b;final JsonNode schema,catalog;
        final Map<String,JsonNode> evidence=new TreeMap<>(),candidates=new TreeMap<>(),events=new TreeMap<>();
        final Map<Object,JsonNode> before=new HashMap<>();
        final Map<Object,Map<String,JsonNode>> reversedFields=new HashMap<>();
        final List<JsonNode> familyRows=new NodeHandles();final List<JsonNode> familyExpected=new ArrayList<>();
        final JsonNode oldCoverage;final String expectedMode;boolean checked;
        final String schemaBinding;final Map<String,Schema> fragments=new HashMap<>();
        Plan(ObjectNode b,ProcessAccounting accounting,JsonNode schema){
            this.b=b;this.schema=schema;schemaBinding=Keys.hash(schema);catalog=ProcessAccounting.catalog(b);Keys keys=new Keys();
            JsonNode pending=accounting.pending();String binding=catalog.path("implementation_configuration").path("host_binding").asText();
            if(!pending.path("producer_binding").asText().equals(binding))throw new IllegalArgumentException("ACCOUNTING_PRODUCER_BINDING");
            Set<String> selected=new HashSet<>(),memberships=new HashSet<>();
            for(JsonNode m:catalog.path("memberships"))if(!memberships.add(m.path("file_id").asText()+"|"+m.path("context_id").asText()))throw new IllegalArgumentException("ACCOUNTING_DUPLICATE_MEMBERSHIP");
            for(JsonNode m:pending.path("anchors")){
                Json.keys(m,"file_id","context_id");
                if(!selected.add(m.path("file_id").asText()+"|"+m.path("context_id").asText()))throw new IllegalArgumentException("ACCOUNTING_DUPLICATE_ANCHOR");
                for(String rule:ProcessAccounting.RULES){
                    ObjectNode e=ProcessAccounting.evidence(keys,m,rule,binding),c=ProcessAccounting.candidate(keys,m,rule,e.path("id").asText());
                    NativeValidation.normalizeSets(e);NativeValidation.normalizeSets(c);
                    evidence.put(e.path("id").asText(),e);candidates.put(c.path("id").asText(),c);
                    events.put(c.path("id").asText(),Json.obj("candidate",Json.obj("dimension",c.path("family").asText().substring(3),"kind",c.path("family"),"source_key",c.path("source_key")),"candidate_id",c.path("id"),"output_fact_ids",c.path("output_fact_ids"),"terminal_state","EMITTED","diagnostic_ids",Json.arr()));
                }
            }
            if(!selected.equals(memberships)||selected.size()*2!=evidence.size())throw new IllegalArgumentException("ACCOUNTING_INPUT_CLOSURE");
            before.put(key(catalog.path("evidence")),without(catalog.path("evidence"),evidence.keySet(),"id"));
            before.put(key(catalog.path("inventory_candidates")),without(catalog.path("inventory_candidates"),candidates.keySet(),"id"));
            before.put(key(b.path("coverage").path("events")),without(b.path("coverage").path("events"),events.keySet(),"candidate_id"));
            oldCoverage=shallow(b.path("coverage"));
            ((ObjectNode)oldCoverage).set("terminal_buckets",oldCoverage.path("terminal_buckets").deepCopy());
            reversedFields.put(key(b.path("coverage")),Map.of("observed_candidates",oldCoverage.path("observed_candidates"),"terminal_candidates",oldCoverage.path("terminal_candidates"),"terminal_buckets",oldCoverage.path("terminal_buckets")));
            reversedFields.put(key(b.path("analysis")),Map.of("achieved_mode",b.path("analysis").path("achieved_mode")));expectedMode=ProcessAccounting.mode(b);
            Map<List<String>,List<JsonNode>> byFamily=new HashMap<>();
            for(JsonNode c:candidates.values())byFamily.computeIfAbsent(List.of(c.path("file_id").asText(),c.path("context_id").asText(),c.path("family").asText()),ignored->new ArrayList<>()).add(c);
            for(JsonNode p:NativeFinalization.payloads(b))for(JsonNode f:p.path("coverage_families"))if(Set.of("JS.NORMALIZATION","JS.VALIDATION").contains(f.path("family").asText())){
                ObjectNode old=f.deepCopy(),expected=old.deepCopy();before.put(key(f),old);familyRows.add(f);
                TreeSet<String> observed=new TreeSet<>(NativeFinalization.strings(f.path("observed_candidate_ids"))),outputs=new TreeSet<>(NativeFinalization.strings(f.path("expected_output_fact_ids")));
                for(JsonNode c:byFamily.getOrDefault(List.of(p.path("source_file_id").asText(),f.path("context_id").asText(),f.path("family").asText()),List.of())){observed.add(c.path("id").asText());outputs.add(c.path("output_fact_ids").get(0).asText());}
                expected.set("observed_candidate_ids",Json.node(observed));expected.set("expected_output_fact_ids",Json.node(outputs));expected.put("reason_code","R13_DECLARED_PROCESS_CHECK_COMPLETED");familyExpected.add(expected);
            }
        }
        void checkBaseIds(Map<String,JsonNode> ids){
            for(String id:evidence.keySet())if(ids.containsKey(id))throw new IllegalArgumentException("ACCOUNTING_ID_ALREADY_IN_BASE");
            for(String id:candidates.keySet())if(ids.containsKey(id))throw new IllegalArgumentException("ACCOUNTING_ID_ALREADY_IN_BASE");
            for(JsonNode c:candidates.values())if(!ids.containsKey(c.path("file_id").asText())||!ids.containsKey(c.path("context_id").asText()))throw new IllegalArgumentException("ACCOUNTING_ANCHOR_NOT_IN_BASE");
            checked=true;
        }
        void fragment(JsonNode row,String definition){
            var compiled=fragments.computeIfAbsent(definition,d->SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(Json.obj("$schema",schema.path("$schema"),"$defs",schema.path("$defs"),"$ref","#/$defs/"+d)));
            if(!compiled.validate(row).isEmpty())throw new IllegalArgumentException("ACCOUNTING_SCHEMA:"+definition);
        }
        void appended(JsonNode rows,Map<String,JsonNode> expected,String field,String definition){
            Set<String> seen=new HashSet<>();String previous=null;
            for(JsonNode row:WorkProgress.completedRows(rows)){
                String id=row.path(field).asText();if(previous!=null&&previous.compareTo(id)>=0)throw new IllegalArgumentException("ACCOUNTING_ARRAY_ORDER_OR_DUPLICATE");previous=id;
                if(expected.containsKey(id)){if(!seen.add(id)||!expected.get(id).equals(row))throw new IllegalArgumentException("ACCOUNTING_FALSE_OR_DUPLICATE_RECORD");fragment(row,definition);}
            }
            if(!seen.equals(expected.keySet()))throw new IllegalArgumentException("ACCOUNTING_MISSING_RECORD");
        }
        Result finish(Json.Written base){
            if(!checked)throw new IllegalStateException("CORE_RESULT_REQUIRED");
            if(!schemaBinding.equals(Keys.hash(schema)))throw new IllegalArgumentException("CHECKED_SCHEMA_CHANGED");
            try(var progress=WorkProgress.begin("accounting_delta_validation",-1)){
                appended(catalog.path("evidence"),evidence,"id","evidence");appended(catalog.path("inventory_candidates"),candidates,"id","candidate");appended(b.path("coverage").path("events"),events,"candidate_id","coverage_event");
                for(int i=0;i<familyRows.size();i++){if(!familyExpected.get(i).equals(familyRows.get(i)))throw new IllegalArgumentException("ACCOUNTING_FAMILY_DELTA");fragment(familyRows.get(i),"coverage_family");progress.add(1);}
                JsonNode coverage=b.path("coverage"),old=oldCoverage;ObjectNode buckets=old.path("terminal_buckets").deepCopy();int added=evidence.size();buckets.put("EMITTED",buckets.path("EMITTED").asInt()+added);
                if(!coverage.path("observed_candidates").isIntegralNumber()||!coverage.path("terminal_candidates").isIntegralNumber()||coverage.path("observed_candidates").asLong()!=old.path("observed_candidates").asLong()+added||coverage.path("terminal_candidates").asLong()!=old.path("terminal_candidates").asLong()+added||!coverage.path("terminal_buckets").equals(buckets)||!b.path("analysis").path("achieved_mode").equals(Json.node(expectedMode)))throw new IllegalArgumentException("ACCOUNTING_COUNTERS_OR_MODE");
                ProcessAccounting.validate(b);progress.complete();
            }
            // Replace ONLY the explicitly verified small delta with its previous state.
            // Every unchanged byte, including source/context/schema evidence, must still match.
            if(!base.equals(digest(b,n->{
                if(!n.isContainerNode())return n;
                Object identity=key(n);Map<String,JsonNode> fields=reversedFields.get(identity);
                if(fields!=null){ObjectNode current=shallow(n);fields.forEach(current::set);return current;}
                return before.getOrDefault(identity,n);
            },"checked_base_unchanged")))throw new IllegalArgumentException("CHECKED_BASE_MUTATED");
            return new Result(b,digest(b,UnaryOperator.identity(),"checked_final_binding"),schema);
        }
    }
}
