package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.jsparser.identity.Keys;

/** JVM-local fixture only: never shares a mutable graph, a validation verdict, or a process result. */
final class ComposedFixture {
    private static DevelopmentAnalysis.Output pristine;
    private static int constructions;
    private static final List<String> consumers=new ArrayList<>();
    private ComposedFixture() {}
    static synchronized DevelopmentAnalysis.Output copy(String consumer)throws Exception {
        if(pristine==null){
            pristine=new DevelopmentAnalysis(ComposedTest.root,TestSupport.node()).analyze("document-example:javascript-composed-oracle-r2","document-defined-input-r2",ComposedTest.inputs());
            constructions++;
        }
        ObjectNode bundle=pristine.bundle().deepCopy();List<ProjectionDecoder> projections=new ArrayList<>();
        JsonNode defs=R4CoreTest.schema().path("$defs");
        for(ProjectionDecoder p:pristine.projections()){
            // Preserve the original raw transport-derived projection for the closure mutation oracle.
            List<JsonNode> lines=new ArrayList<>();
            for(var entry:p.kinds.entrySet())lines.add(Json.obj("channel","RECORD_BATCH","record",Json.obj("handle",entry.getKey(),"record_kind",entry.getValue(),"value",p.raw(entry.getKey()).deepCopy())));
            for(JsonNode row:p.observations)lines.add(Json.obj("channel","CANDIDATE_BATCH","record",row.deepCopy()));
            for(JsonNode row:p.blocks)lines.add(Json.obj("channel","BLOCK_OBSERVATION_BATCH","record",row.deepCopy()));
            ProjectionDecoder clone=new ProjectionDecoder(p.source,p.context,p.region,p.parseUnit,p.offset,p.length,new Keys(),defs,Set.of(p.source.fileId(),p.context,p.region,p.parseUnit),lines);
            for(JsonNode payload:NativeFinalization.payloads(bundle))for(JsonNode unit:payload.path("parse_units"))if(unit.path("id").asText().equals(p.parseUnit)&&unit.has("source_map_id"))clone.mapped(ComposedTest.find(payload.path("source_maps"),"id",unit.path("source_map_id").asText()));
            for(var entry:p.values.entrySet())clone.values.put(entry.getKey(),entry.getValue().deepCopy());
            projections.add(clone);
        }
        // Trace records are copied as data; no worker/CLI operation or publication is cached/replayed.
        List<WorkerSession.Result> phases=new ArrayList<>();
        for(var p:pristine.phases())phases.add(new WorkerSession.Result(p.job(),p.request().deepCopy(),p.completion().deepCopy(),p.lines().stream().map(n->(JsonNode)n.deepCopy()).toList(),p.elapsedMs(),p.handoffReadNs()));
        consumers.add(consumer);writeCounts();
        return new DevelopmentAnalysis.Output(bundle,pristine.measurements().deepCopy(),projections,phases,pristine.inputBindings().deepCopy());
    }
    static synchronized int constructions(){return constructions;}
    static Path evidence(){return Path.of(System.getProperty("context.setup.evidence","target/test-output/context-setup/development-setup"));}
    private static void writeCounts()throws Exception {
        Files.createDirectories(evidence());
        Files.write(evidence().resolve("composed-counts.json"),Json.bytes(Json.obj("jvm_pid",ProcessHandle.current().pid(),"fixture_constructions",constructions,"copy_consumers",consumers,"source_files_per_construction",4,"source_bytes_per_construction",570,"worker_phase_count",pristine.phases().size(),"worker_phases",pristine.phases().stream().map(p->p.request().path("phase").asText()).toList(),"validation_verdict_cached",false)));
    }
}
