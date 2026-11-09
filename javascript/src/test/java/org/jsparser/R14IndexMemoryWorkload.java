package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.lang.management.*;
import java.nio.file.*;
import java.util.*;
import org.jsparser.common.Hashing;

/** Generated independent IDs; never retains an ordinary copy of the staged graph. */
public final class R14IndexMemoryWorkload {
    static final Path ROOT=TestSupport.root();
    static Path outputPath;static int scale;static long storedVisits,ordinaryVisits,bitsetBytes;
    static String id(String kind,int i){return kind+":"+Hashing.sha256Hex("independent-index-control/"+kind+"/"+i);}
    static ObjectNode input(GraphSpill store,int count,int multiplicity) {
        ObjectNode root=Json.obj();ArrayNode facts=store.factory.arrayNode(),candidates=store.factory.arrayNode(),events=store.factory.arrayNode();
        ObjectNode payload=Json.obj("native_candidate_universe",candidates,"inventory_candidates",Json.arr(),"source_file_id","file:control","coverage_families",Json.arr());
        root.set("extensions",Json.arr(Json.obj("payload",payload)));root.set("facts",facts);root.set("shared_view",facts);
        root.set("ordinary_metadata",Json.obj("description","ordinary non-ID root","contexts",Json.arr("context:0","context:1","context:2","context:3")));
        ArrayNode ordinary=Json.arr();for(int i=0;i<7;i++)ordinary.add(Json.obj("id",id("ordinary",i),"value",i));root.set("ordinary_definitions",ordinary);
        root.set("diagnostics",Json.arr());root.set("relations",Json.arr());root.set("invocation_sites",Json.arr());
        try(var progress=WorkProgress.begin("independent_generation",count)){
            for(int i=0;i<count;i++) {
                // Each short-lived ordinary row is copied with a fresh copier and released.
                String fact=id("reference",i),candidate=id("candidate",i);
                ObjectNode f=Json.obj("id",fact,"file_id","file:control","context_id","context:"+(i%4),"kind","IDENTIFIER","text","source-name-"+i,"metadata",Json.obj("ordinal",i,"non_id",Json.arr(i,i+1)));
                facts.add(store.new Copier().copy(f));
                if(i==0)((ObjectNode)facts.get(0)).set("ordinary_alias",root.path("ordinary_metadata"));
                ArrayNode outputs=Json.arr();for(int j=0;j<multiplicity;j++)outputs.add(id("reference",(i+j)%count));
                ObjectNode c=Json.obj("id",candidate,"file_id","file:control","context_id","context:"+(i%4),"family","JS.REFERENCE","output_fact_ids",outputs,"diagnostic_ids",Json.arr());
                candidates.add(store.new Copier().copy(c));
                events.add(store.new Copier().copy(Json.obj("candidate_id",candidate,"terminal_state","EMITTED","output_fact_ids",outputs,"diagnostic_ids",Json.arr())));
                progress.add(1);
            }
        }
        root.set("coverage",Json.obj("events",events,"observed_candidates",count,"terminal_candidates",count,"terminal_buckets",Json.obj("EMITTED",count)));
        return root;
    }
    static ObjectNode snapshot(String phase,GraphSpill s,Map<String,JsonNode> facts,Map<String,JsonNode> candidates,long start)throws Exception {
        long pre=ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
        if(scale==20000&&(phase.equals("indexes_live_after_consumption")||phase.equals("indexes_released"))){
            Path jcmd=Path.of(System.getProperty("java.home"),"bin","jcmd.exe");
            Process diagnostic=new ProcessBuilder(jcmd.toString(),Long.toString(ProcessHandle.current().pid()),"GC.class_histogram").redirectErrorStream(true).redirectOutput(outputPath.resolve(phase+".histogram.txt").toFile()).start();
            if(!diagnostic.waitFor(15,java.util.concurrent.TimeUnit.SECONDS)){diagnostic.destroy();throw new IllegalStateException("OWNED_DIAGNOSTIC_TIMEOUT");}if(diagnostic.exitValue()!=0)throw new IllegalStateException("OWNED_DIAGNOSTIC_FAILED");
        }else System.gc(); // Test-only controlled retention measurement, never a production treatment.
        Thread.sleep(100);
        int live=0;for(var ref:s.live.values())if(ref.get()!=null)live++;
        long gcMs=0,gcCount=0;for(var gc:ManagementFactory.getGarbageCollectorMXBeans()){gcMs+=gc.getCollectionTime();gcCount+=gc.getCollectionCount();}
        ObjectNode row=Json.obj("phase",phase,"elapsed_ms",(System.nanoTime()-start)/1000000,"heap_before_gc",pre,"heap_after_gc",ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(),"heap_max",Runtime.getRuntime().maxMemory(),"gc_ms",gcMs,"gc_count",gcCount,"weak_entries_before_reap",s.live.size(),"live_wrappers",live,"page_metadata_payload_bytes",s.pages.size()*96L,"page_metadata_estimate_bytes",s.pages.size()*176L,"external_container_roots",s.external.size(),"graph",s.metrics());
        row.put("workload_stored_visited",storedVisits);row.put("workload_ordinary_seen",ordinaryVisits);row.put("workload_exact_bitset_capacity_bytes",bitsetBytes);
        if(facts!=null){row.put("definitions",facts.size());row.put("candidates",candidates.size());row.put("id_utf8_bytes_estimate",facts.size()*74L+candidates.size()*74L);row.set("definition_index",indexMetrics(facts));row.set("candidate_index",indexMetrics(candidates));}
        return row;
    }
    static JsonNode indexMetrics(Map<String,JsonNode> index)throws Exception {
        try{var method=index.getClass().getDeclaredMethod("metrics");method.setAccessible(true);return (JsonNode)method.invoke(index);}
        catch(NoSuchMethodException absent){var field=HashMap.class.getDeclaredField("table");field.setAccessible(true);Object[] table=(Object[])field.get(index);return Json.obj("entries",index.size(),"table_capacity",table==null?0:table.length,"strong_node_value_roots",index.size(),"string_key_roots",index.size());}
    }
    static void countWalk(JsonNode root){GraphWalk.Seen seen=new GraphWalk.Seen();Deque<Iterator<JsonNode>> stack=new ArrayDeque<>();stack.push(List.of(root).iterator());while(!stack.isEmpty()){var it=stack.peek();if(!it.hasNext()){stack.pop();continue;}JsonNode n=it.next();if(!n.isContainerNode()||!seen.add(n))continue;stack.push(n.elements());}storedVisits=0;bitsetBytes=0;for(BitSet b:seen.stored.values()){storedVisits+=b.cardinality();bitsetBytes+=b.size()/8L;}ordinaryVisits=seen.ordinary.size();}
    static void addExpectedFamilies(ObjectNode root,GraphSpill store,int count,int multiplicity){
        ArrayNode families=(ArrayNode)root.path("extensions").get(0).path("payload").path("coverage_families");
        // Independent expected IDs from the input formula, never derived from mapper output.
        for(int context=0;context<4;context++){
            TreeSet<String> observed=new TreeSet<>(),outputs=new TreeSet<>();for(int i=context;i<count;i+=4){observed.add(id("candidate",i));for(int j=0;j<multiplicity;j++)outputs.add(id("reference",(i+j)%count));}
            ArrayNode o=store.factory.arrayNode(),f=store.factory.arrayNode();for(String key:observed)o.add(key);for(String key:outputs)f.add(key);
            families.add(Json.obj("context_id","context:"+context,"family","JS.REFERENCE","observed_candidate_ids",o,"expected_output_fact_ids",f));
        }
    }
    static void consume(ObjectNode root,Map<String,JsonNode> facts,Map<String,JsonNode> candidates,int count,int multiplicity){
        int done=0;try(var progress=WorkProgress.begin("independent_event_consumption",count)){
        for(JsonNode e:root.path("coverage").path("events")){
            JsonNode c=candidates.get(e.path("candidate_id").asText());
            if(c==null||!e.equals(NativeFinalization.expectedEvent(c,e,facts,root.path("diagnostics"))))throw new AssertionError("event expectation");
            if(c.path("output_fact_ids").size()!=multiplicity)throw new AssertionError("reference multiplicity");int j=0;
            for(JsonNode ref:c.path("output_fact_ids")){int expected=(done+j++)%count;if(!ref.asText().equals(id("reference",expected))||facts.get(ref.asText()).path("metadata").path("ordinal").asInt()!=expected)throw new AssertionError("independent fact lookup");}
            done++;progress.add(1);
        }}if(done!=count)throw new AssertionError("lost candidate");
    }
    public static void main(String[] args)throws Exception {
        Path output=Path.of(args[0]);outputPath=output;Files.createDirectories(output);int count=Integer.parseInt(args[1]),multiplicity=Integer.parseInt(args[2]);scale=count;long start=System.nanoTime();ArrayNode phases=Json.arr();
        try(GraphSpill s=new GraphSpill(ROOT,32,2L<<30)){
            ObjectNode root=input(s,count,multiplicity);if(args.length>3&&args[3].equals("families"))addExpectedFamilies(root,s,count,multiplicity);countWalk(root);s.flushAndEvict();
            phases.add(snapshot("generated_released_input",s,null,null,start));
            Map<String,JsonNode> facts=NativeFinalization.definitions(root),candidates=NativeFinalization.candidates(root);
            if(facts.size()!=2*count+7||candidates.size()!=count)throw new AssertionError("independent cardinality");
            phases.add(snapshot("indexes_live_before_consumption",s,facts,candidates,start));
            consume(root,facts,candidates,count,multiplicity);
            phases.add(snapshot("indexes_live_after_consumption",s,facts,candidates,start));
            java.lang.ref.Reference.reachabilityFence(facts);java.lang.ref.Reference.reachabilityFence(candidates);
            if(facts instanceof AutoCloseable c)c.close();if(candidates instanceof AutoCloseable c)c.close();facts=null;candidates=null;
            s.flushAndEvict();phases.add(snapshot("indexes_released",s,null,null,start));
            NativeFinalization.validate(root);
            s.flushAndEvict();phases.add(snapshot("production_finalization_validated",s,null,null,start));
            Json.writeNew(output.resolve("result.json"),Json.obj("count",count,"reference_multiplicity",multiplicity,"actual_production_lookup_and_finalization",true,"independent_expected_events",count,"full_subject",false,"phases",phases));
        }
    }
}
