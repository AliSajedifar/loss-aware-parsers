package org.jsparser;

import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.lang.management.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Opt-in operational snapshots of already-live counters. No graph walks, node reads or forced GC. */
final class IndexTelemetry {
    private IndexTelemetry() {}
    static ObjectNode snapshot(String phase,ExactNodeIndex publicDefinitions,ExactNodeIndex validationDefinitions,ExactNodeIndex candidates){
        ObjectNode row=JsonNodeFactory.instance.objectNode();
        row.put("format","R14_INDEX_LIVE_V1").put("attempt",WorkProgress.ATTEMPT).put("phase",phase)
            .put("utc",Instant.now().toString()).put("useful_completed_work",WorkProgress.globalCompleted);
        if(publicDefinitions!=null)row.set("public_definitions",publicDefinitions.metrics());
        if(validationDefinitions!=null)row.set("validation_definitions_including_diagnostic_analysis_ids",validationDefinitions.metrics());
        if(candidates!=null)row.set("candidates",candidates.metrics());
        var heap=ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        row.put("heap_used_bytes",heap.getUsed()).put("heap_committed_bytes",heap.getCommitted()).put("heap_max_bytes",heap.getMax());
        Set<String> heapPools=new HashSet<>();for(var pool:ManagementFactory.getMemoryPoolMXBeans())if(pool.getType()==MemoryType.HEAP)heapPools.add(pool.getName());
        long latest=-1,after=0,collections=0,collectionMillis=0;
        for(var gc:ManagementFactory.getGarbageCollectorMXBeans()){
            collections+=Math.max(0,gc.getCollectionCount());collectionMillis+=Math.max(0,gc.getCollectionTime());
            if(gc instanceof com.sun.management.GarbageCollectorMXBean extended){var info=extended.getLastGcInfo();if(info!=null&&info.getEndTime()>latest){latest=info.getEndTime();after=0;for(var e:info.getMemoryUsageAfterGc().entrySet())if(heapPools.contains(e.getKey()))after+=e.getValue().getUsed();}}
        }
        row.put("gc_collections",collections).put("gc_collection_time_ms",collectionMillis)
            .put("natural_post_gc_status",latest<0?"UNAVAILABLE":"LATEST_NATURAL_COLLECTION_NOT_BOUNDARY_RETAINED_SIZE");
        if(latest>=0)row.put("natural_post_gc_heap_bytes",after).put("natural_gc_end_uptime_ms",latest);
        GraphSpill store=WorkProgress.store;
        if(store!=null&&!store.closed){ObjectNode graph=store.metrics();graph.put("weak_wrapper_metadata_entries",store.live.size())
            .put("page_metadata_payload_bytes",store.pages.size()*96L).put("page_metadata_estimated_bytes",store.pages.size()*176L)
            .put("cached_pages_current",store.cache.size());row.set("graph",graph);}
        return row;
    }
    static void record(String phase,ExactNodeIndex publicDefinitions,ExactNodeIndex validationDefinitions,ExactNodeIndex candidates){
        if(!"1".equals(System.getProperty("jsparser.resources.index_telemetry")))return;
        write(snapshot(phase,publicDefinitions,validationDefinitions,candidates));
    }
    static void predicates(String phase,long containers,long objects,long spans,long mapped,long resolutions,long domains,long sets,long active){
        if(!"1".equals(System.getProperty("jsparser.resources.index_telemetry")))return;
        ObjectNode row=snapshot(phase,null,null,null),counts=JsonNodeFactory.instance.objectNode();
        counts.put("container_occurrences",containers).put("object_occurrences",objects).put("span_coordinate_checks",spans)
            .put("mapped_fact_checks",mapped).put("resolution_question_checks",resolutions).put("domain_predicate_dispatches",domains)
            .put("declared_set_fields_checked",sets).put("active_diagnostic_predicate_dispatches",active);
        row.set("validation_predicates",counts);write(row);
    }
    static void definitions(ObjectNode counts){
        if(!"1".equals(System.getProperty("jsparser.resources.index_telemetry")))return;
        ObjectNode row=snapshot("validation_definition_traversal_coverage",null,null,null);
        row.set("definition_traversal",counts);write(row);
    }
    static void finalization(ObjectNode counts){
        if(!"1".equals(System.getProperty("jsparser.resources.index_telemetry")))return;
        ObjectNode row=snapshot("validation_finalization_join_coverage",null,null,null);
        row.set("finalization_joins",counts);write(row);
    }
    private static void write(ObjectNode row){
        String path=System.getProperty("jsparser.progress.file");if(path==null)throw new IllegalStateException("INDEX_TELEMETRY_REQUIRES_PROGRESS_FILE");
        try{Files.writeString(Path.of(path+".indexes.jsonl"),Json.canonical(row)+"\n",StandardOpenOption.CREATE,StandardOpenOption.APPEND);}
        catch(IOException e){throw new UncheckedIOException("INDEX_TELEMETRY_FAILED",e);}
    }
}
