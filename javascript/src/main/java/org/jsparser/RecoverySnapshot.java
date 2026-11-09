package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.io.*;
import java.util.*;
import org.jsparser.identity.Keys;

/** Private raw scientific work. Its marker certifies byte closure, never semantic acceptance. */
final class RecoverySnapshot {
    static final String VERSION="javascript-private-resolved-graph-v2";
    static final String STATUS="RESOLVED_GRAPH_FINALIZATION_PENDING";
    static final String LEGACY_VERSION="javascript-private-frozen-graph-v1",LEGACY_STATUS="FROZEN_NATIVE_GRAPH_VALIDATION_PENDING";
    static final Set<String> MEMBERS=Set.of("graph.json","continuation.json","snapshot.json");
    static final long META_CAP=16L<<20;
    static final class Saved extends IOException {Saved(Path path){super(STATUS+": "+path);}}
    record Loaded(ObjectNode bundle,ObjectNode inputs,ArrayNode measurements,ProcessAccounting accounting,Json.Written bytes,JsonNode marker){}
    static Path location(Path destination){return destination.resolveSibling(destination.getFileName()+".recovery");}
    static void durableMove(Path part,Path finalPath)throws IOException {
        try(var channel=FileChannel.open(part,StandardOpenOption.WRITE)){channel.force(true);}
        Files.move(part,finalPath); // no REPLACE_EXISTING; completion marker is always last
    }
    static JsonNode member(String name,Json.Written value){return Json.obj("path",name,"byte_length",value.bytes(),"sha256",value.sha256());}
    static Json.Written write(Path dir,String name,JsonNode value,long cap)throws IOException {
        if(Files.getFileStore(dir).getUsableSpace()<(256L<<20))throw new IOException("RECOVERY_DISK_PRESSURE");
        Path part=dir.resolve(name+".part");Json.Written bytes=Json.writeNewBounded(part,value,cap);durableMove(part,dir.resolve(name));return bytes;
    }
    static Json.Written save(Path project,Path dir,ObjectNode b,ObjectNode inputs,ArrayNode measurements,ProcessAccounting accounting,JsonNode request,JsonNode schema)throws Exception {
        PackageDelivery.safeOwned(project,dir);Files.createDirectory(dir);WorkerSession.privateDirectory(dir);
        Json.Written graph=write(dir,"graph.json",b,PackageDelivery.MEMBER_CAP);
        ObjectNode continuation=Json.obj("input_bindings",inputs,"measurements",measurements,"accounting",accounting.pending(),"project_checks","PENDING");
        Json.Written metadata=write(dir,"continuation.json",continuation,META_CAP);
        ObjectNode marker=Json.obj("operational_version",VERSION,"status",STATUS,"request_binding",request,"schema_sha256",Keys.hash(schema),"producer_binding",request.path("host_binding"),"validation_results","NONE","compatibility","EXACT_IMPLEMENTATION_ONLY","members",Json.arr(member("graph.json",graph),member("continuation.json",metadata)),"publication","NOT_PUBLISHED","m6","NOT_QUALIFIED");
        write(dir,"snapshot.json",marker,META_CAP);
        System.out.println("RECOVERY_SNAPSHOT_SAVED "+dir+" "+graph.sha256()+" "+graph.bytes()+" "+STATUS);
        if(Boolean.getBoolean("jsparser.recovery.stop_after_save"))throw new Saved(dir);
        return graph;
    }
    static Json.Written binding(JsonNode m)throws IOException {
        String digest=Json.str(m,"sha256");if(!digest.matches("[0-9a-f]{64}"))throw new IOException("RECOVERY_DIGEST_DOMAIN");
        return new Json.Written(Json.integer(m,"byte_length",PackageDelivery.MEMBER_CAP),digest);
    }
    static Loaded load(Path project,Path dir,JsonNode request,JsonNode schema)throws Exception {
        PackageDelivery.safeOwned(project,dir);PackageDelivery.storage(project,"check",dir,null);
        if(!PackageDelivery.members(dir).equals(MEMBERS))throw new IOException("RECOVERY_TORN_OR_UNEXPECTED_MEMBERS");
        JsonNode marker=Json.read(WorkerSession.regular(dir,"snapshot.json"),META_CAP);
        boolean pending=VERSION.equals(marker.path("operational_version").asText())&&STATUS.equals(marker.path("status").asText());
        boolean legacy=LEGACY_VERSION.equals(marker.path("operational_version").asText())&&LEGACY_STATUS.equals(marker.path("status").asText());
        if((!pending&&!legacy)||!marker.path("validation_results").asText().equals("NONE")||!marker.path("compatibility").asText().equals("EXACT_IMPLEMENTATION_ONLY")||!marker.path("request_binding").equals(request)||!marker.path("producer_binding").equals(request.path("host_binding"))||!marker.path("schema_sha256").asText().equals(Keys.hash(schema)))throw new IOException("RECOVERY_INCOMPATIBLE_BINDING_OR_VERSION");
        if(marker.path("members").size()!=2||!marker.path("members").get(0).path("path").asText().equals("graph.json")||!marker.path("members").get(1).path("path").asText().equals("continuation.json"))throw new IOException("RECOVERY_MEMBER_LIST");
        JsonNode continuation;
        // Metadata must remain ordinary memory, separate from the bounded graph.
        JsonNodeFactory factory=Json.MAPPER.getNodeFactory();Json.MAPPER.setNodeFactory(JsonNodeFactory.instance);
        try{continuation=Json.readBoundStream(WorkerSession.regular(dir,"continuation.json"),META_CAP,binding(marker.path("members").get(1)));}
        finally{Json.MAPPER.setNodeFactory(factory);}
        Json.Written bytes=binding(marker.path("members").get(0));ObjectNode graph;
        try(var progress=WorkProgress.begin("recovery_graph_intake",-1)){
            graph=(ObjectNode)Json.readBoundStream(WorkerSession.regular(dir,"graph.json"),PackageDelivery.MEMBER_CAP,bytes);progress.complete();
        }
        Json.keys(continuation,"input_bindings","measurements","accounting","project_checks");
        if(!continuation.path("input_bindings").isObject()||!continuation.path("measurements").isArray()||!continuation.path("project_checks").asText().equals("PENDING")||!ProcessAccounting.catalog(graph).path("implementation_configuration").path("host_binding").equals(request.path("host_binding"))||!continuation.path("input_bindings").path("implementation_configuration").path("host_binding").equals(request.path("host_binding")))throw new IOException("RECOVERY_PRODUCER_OR_PENDING_STATE");
        return new Loaded(graph,(ObjectNode)continuation.path("input_bindings"),(ArrayNode)continuation.path("measurements"),ProcessAccounting.restore(continuation.path("accounting")),bytes,marker);
    }
    static void finalizePending(ObjectNode bundle,ArrayNode measurements){
        long start=System.nanoTime();
        NativeFinalization.refreshAfterUnchangedResolution(bundle);
        NativeValidation.canonicalOrder(bundle);
        measurements.add(NativeValidation.lastNormalizationMetrics.deepCopy());
        measurements.add(Json.obj("phase","host_finalization","elapsed_ns",System.nanoTime()-start));
    }
    static void recover(Path project,String requestPath,Path dir,Path destination,String cause)throws Exception {
        if(cause.isBlank())throw new IOException("EXPLICIT_RECOVERY_CAUSE_REQUIRED");
        if(Files.exists(destination))throw new FileAlreadyExistsException(destination.toString());
        JsonNode binding=PackageInput.capture(project,requestPath),schema=SourceView.schema(project,SourceView.route(binding.path("policy")));
        Loaded saved=load(project,dir,binding,schema);
        ProjectInventory inventory=!requestPath.equals("oracle")&&SourceView.projectRoute(binding.path("policy"))?new ProjectInventory(Path.of(requestPath)):null;
        long start=System.nanoTime(),workers=WorkerSession.runCalls,cores=NativeValidation.coreInvocations,analyses=DevelopmentAnalysis.analysisCalls,resolutions=NativeResolver.resolveCalls;
        boolean pending=STATUS.equals(saved.marker().path("status").asText());
        if(pending)finalizePending(saved.bundle(),saved.measurements());
        // v2 bytes precede ordering. Only v1 bytes already represent the checked base.
        var result=CheckedContinuation.validateAndComplete(saved.bundle(),schema,saved.accounting(),pending?null:saved.bytes(),inventory,saved.measurements());
        if(!binding.equals(PackageInput.capture(project,requestPath)))throw new IOException("RECOVERY_INPUT_CHANGED");
        saved.measurements().add(Json.obj("phase","recovery_continuation","elapsed_ns",System.nanoTime()-start,"nested_phases",true,"parser_worker_calls",WorkerSession.runCalls-workers,"source_construction_calls",DevelopmentAnalysis.analysisCalls-analyses,"global_resolution_calls",NativeResolver.resolveCalls-resolutions,"core_validation_calls",NativeValidation.coreInvocations-cores,"cause",cause,"snapshot_path",dir.toString(),"producer_binding",binding.path("host_binding"),"validator_binding",binding.path("host_binding")));
        new PackageDelivery(project,destination).produce(new DevelopmentAnalysis.Output(saved.bundle(),saved.measurements(),List.of(),List.of(),saved.inputs(),result),binding);
    }
}
