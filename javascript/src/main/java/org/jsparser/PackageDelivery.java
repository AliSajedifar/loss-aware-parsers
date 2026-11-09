package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.jsparser.common.Hashing;
import org.jsparser.identity.Keys;

/** Parser-owned local package lifecycle. A checkpoint is a closed semantic stage, never worker output. */
public final class PackageDelivery {
    public static final long PACKAGE_CAP=ResourceLimits.bytes("package_bytes",1L<<30), MEMBER_CAP=ResourceLimits.bytes("artifact_bytes",256L<<20);
    static long checkpointMetadataCap(){return ResourceLimits.value("checkpoint_metadata_bytes",1L<<20,Integer.MAX_VALUE-1);}
    static final String POLICY="WINDOWS_LOCAL_NTFS_R13";
    final Path project,attempt,stage;final String attemptId=UUID.randomUUID().toString();
    final ArrayNode phases=Json.arr(),post=Json.arr(),artifacts=Json.arr();
    final String stopAfter;long disk;boolean viewPackage;
    static String roleVersion(PackageRoles.Role r,boolean view){return !view?r.version():r.name().equals("CANONICAL_SCIENTIFIC_PAYLOAD")?SourceView.SCHEMA:r.name().equals("JAVASCRIPT_STATIC_SEMANTICS_EXTENSION")?SourceView.EXT:Set.of("EVIDENCE_SIDECAR","JAVASCRIPT_PATH_SCOPE_LEDGER","NATIVE_COVERAGE_LOSS_RECORD").contains(r.name())?r.version()+"-source-view-1":r.version();}
    public PackageDelivery(Path project,Path attempt){this(project,attempt,"");}
    PackageDelivery(Path project,Path attempt,String stopAfter){this.project=project;this.attempt=attempt;this.stage=attempt.resolve("stage");this.stopAfter=stopAfter;}
    static ObjectNode limits(){return Json.obj("java_heap_bytes",Runtime.getRuntime().maxMemory(),"node_old_space_bytes",(long)ResourceLimits.nodeMiB()<<20,"owned_job_committed_bytes",ResourceLimits.bytes("owned_job_bytes",2L<<30),"worker_phase_ms",ResourceLimits.phaseMs(),"launcher_ms",ResourceLimits.launcherMs(),"record_bytes",WorkerSession.RECORD_CAP,"worker_handoff_bytes",WorkerSession.JOB_CAP,"native_canonical_bytes",MEMBER_CAP,"package_artifact_bytes",MEMBER_CAP,"aggregate_package_disk_bytes",PACKAGE_CAP,"input_file_bytes",ResourceLimits.inputFile(),"input_collection_bytes",ResourceLimits.inputCollection(),"input_entries",ResourceLimits.entries(),"input_depth",ResourceLimits.depth());}
    static final class CheckpointReady extends IOException {CheckpointReady(){super("CHECKPOINT_READY_NOT_PUBLISHED");}}
    void checkStop(String boundary)throws IOException{if(Thread.currentThread().isInterrupted())throw new IOException("INTERRUPTED_AT_"+boundary);if(stopAfter.equals(boundary)){if(boundary.equals("CHECKPOINT"))throw new CheckpointReady();throw new IOException("INTERRUPTED_AT_"+boundary);}}
    void phase(ArrayNode rows,String name,long start,long read,long written){rows.add(Json.obj("phase",name,"status","MEASURED","elapsed_ms",(System.nanoTime()-start)/1_000_000,"logical_bytes_read",read,"logical_bytes_written",written));}
    void reserve(long bytes)throws IOException{if(bytes<0||bytes>MEMBER_CAP||bytes>PACKAGE_CAP-disk)throw new IOException("PACKAGE_DISK_CAP");disk+=bytes;}
    Json.Written write(Path path,JsonNode node)throws IOException {
        checkStop("BEFORE_MEMBER");Files.createDirectories(path.getParent());
        Json.Written out=Json.writeNewBounded(path,node,Math.min(MEMBER_CAP,PACKAGE_CAP-disk));reserve(out.bytes());return out;
    }
    void member(int i,JsonNode value)throws IOException {
        var r=PackageRoles.ROLES.get(i);Json.Written bytes=write(stage.resolve(r.path()),value);
        ResourceLimits.progress("package_member_"+i,bytes.bytes());
        artifacts.add(Json.obj("role",r.name(),"path_key",r.key(),"path",r.path(),"byte_length",bytes.bytes(),"sha256",bytes.sha256(),"format_version",roleVersion(r,viewPackage)));checkStop("MEMBER_"+i);
    }
    static void safeOwned(Path project,Path destination)throws IOException {
        if(!destination.toAbsolutePath().normalize().startsWith(project.toAbsolutePath().normalize())||destination.equals(project))throw new IOException("OUTPUT_NOT_PROJECT_OWNED");
        for(Path p=destination.getParent();p!=null;p=p.getParent())if(Files.exists(p,LinkOption.NOFOLLOW_LINKS)&&(Files.isSymbolicLink(p)||Files.readAttributes(p,java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).isOther()||!p.toRealPath().toString().equalsIgnoreCase(p.toAbsolutePath().normalize().toString())))throw new IOException("OUTPUT_LINK_ANCESTOR");
    }
    static JsonNode storage(Path project,String action,Path path,Path destination)throws Exception {
        if(Thread.currentThread().isInterrupted())throw new InterruptedException("STOPPED_NO_STORAGE_WORK");
        if(!System.getProperty("os.name").startsWith("Windows"))throw new IOException("PLATFORM_PUBLICATION_UNQUALIFIED");
        List<String> args=new ArrayList<>(List.of("powershell.exe","-NoProfile","-NonInteractive","-ExecutionPolicy","Bypass","-File",project.resolve("tools/package-storage.ps1").toString(),"-Action",action,"-Stage",path.toString()));if(destination!=null)args.addAll(List.of("-Destination",destination.toString()));
        Process p=new ProcessBuilder(args).redirectErrorStream(true).start();
        var response=java.util.concurrent.CompletableFuture.supplyAsync(()->{try{return p.getInputStream().readNBytes(65537);}catch(IOException e){throw new UncheckedIOException(e);}});
        try {
            while(!p.waitFor(250,TimeUnit.MILLISECONDS)){HeapHealth.check();if(response.isDone()&&response.get().length>65536)throw new IOException("STORAGE_RESPONSE_CAP");}
            byte[] bytes=response.get();if(bytes.length>65536)throw new IOException("STORAGE_RESPONSE_CAP");String text=new String(bytes,java.nio.charset.StandardCharsets.UTF_8);if(p.exitValue()!=0)throw new IOException("STORAGE_BOUNDARY:"+text);return Json.parse(text.trim().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }catch(InterruptedException stop){Thread.currentThread().interrupt();throw stop;}
        finally{if(p.isAlive())p.destroyForcibly();p.getInputStream().close();}
    }
    static ArrayNode processRecords(){return Json.arr(Json.obj("role","JAVA_HOST","status","NOT_MEASURED","effective_heap_limit_bytes",Runtime.getRuntime().maxMemory()),Json.obj("role","NODE_WORKER","status","NOT_MEASURED","effective_heap_limit_bytes",(long)ResourceLimits.nodeMiB()<<20));}
    static ArrayNode limitations(){return Json.arr("Per-process RSS and simultaneous committed/RSS peaks are measured externally by run-bounded.ps1; immutable in-process telemetry cannot predict final launcher values.","Logical bytes cover named serialization/readback operations; OS cache and runtime/dependency reads are not measured.","Elapsed phases are nonoverlapping here; worker child timings in measurements.json must not be added to parent elapsed times.","Receipt observations exclude the receipt's own final write. Local current-owner filesystem policy does not resist hostile concurrent same-owner mutation.");}
    void failed(Exception failure)throws IOException {
        Json.writeNew(attempt.resolve("failed-"+attemptId+".json"),Json.obj("attempt_id",attemptId,"status",Files.exists(attempt.resolve("package"))?"PUBLICATION_UNCONFIRMED":"UNPUBLISHED","cause",failure.toString(),"phase_records",phases,"post_index_measurements",Json.obj("measurement_status","PARTIAL","phase_records",post,"process_records",processRecords(),"measurement_limitations",limitations()),"actual_intake_status","NOT_EXECUTED","resource_limits",limits()));
    }
    public void produce(DevelopmentAnalysis.Output output,JsonNode requestBinding)throws Exception {
        viewPackage=SourceView.active(output.bundle());safeOwned(project,attempt);Files.createDirectory(attempt);WorkerSession.privateDirectory(attempt);Files.createDirectory(stage);
        try {
            productionPhases(output.measurements());
            if(output.checked()==null)NativeValidation.validate(output.bundle(),schema(project,output.bundle()));
            long start=System.nanoTime();member(0,output.bundle());phase(phases,"semantic_serialization",start,0,disk);ResourceLimits.progress("semantic_serialized",disk);
            if(output.checked()!=null)output.checked().check(output.bundle(),new Json.Written(artifacts.get(0).path("byte_length").asLong(),artifacts.get(0).path("sha256").asText()),schema(project,output.bundle()),requestBinding.path("host_binding").asText());
            Json.writeNew(attempt.resolve("input-bindings.json"),output.inputBindings());Json.writeNew(attempt.resolve("measurements.json"),output.measurements());
            Json.writeNew(attempt.resolve("checkpoint.json"),Json.obj("format_version","javascript-closed-semantic-checkpoint-r13","boundary","COMPLETE_NATIVE_SEMANTIC_STAGE","request_binding",requestBinding,"input_bindings_sha256",Keys.hash(output.inputBindings()),"semantic_member",artifacts.get(0),"original_attempt_id",attemptId));
            checkStop("CHECKPOINT");finish(output.bundle(),output.inputBindings(),output.measurements());
        }catch(CheckpointReady ready){throw ready;}catch(Exception e){failed(e);throw e;}
    }
    public void resume(JsonNode currentRequestBinding,String cause)throws Exception {
        if(cause.isBlank())throw new IllegalArgumentException("EXPLICIT_RETRY_CAUSE_REQUIRED");safeOwned(project,attempt);
        try {
            JsonNode cp=Json.read(attempt.resolve("checkpoint.json"),checkpointMetadataCap());JsonNode inputs=Json.read(attempt.resolve("input-bindings.json"),16L<<20);
            if(!cp.path("boundary").asText().equals("COMPLETE_NATIVE_SEMANTIC_STAGE")||!cp.path("request_binding").equals(currentRequestBinding)||!cp.path("input_bindings_sha256").asText().equals(Keys.hash(inputs)))throw new IOException("CHECKPOINT_BINDING_CHANGED");
            if(Files.exists(attempt.resolve("package")))throw new IOException("PUBLISHED_OR_UNCONFIRMED_USE_VERIFY_PACKAGE");
            storage(project,"check",stage,null);Set<String> members=members(stage);if(!members.equals(Set.of("semantic/bundle.json")))throw new IOException("RESUME_REQUIRES_EXACT_CLOSED_STAGE_NO_PARTIAL_ROLE_REUSE");
            JsonNode a=cp.path("semantic_member");verifyBinding(stage,a);long start=System.nanoTime();
            ObjectNode bundle=(ObjectNode)Json.readStream(stage.resolve("semantic/bundle.json"),MEMBER_CAP);viewPackage=SourceView.active(bundle);NativeValidation.validate(bundle,schema(project,bundle));
            phase(phases,"checkpoint_readback_validation",start,a.path("byte_length").asLong(),0);artifacts.add(a);reserve(a.path("byte_length").asLong());
            Json.writeNew(attempt.resolve("retry-"+attemptId+".json"),Json.obj("attempt_id",attemptId,"previous_attempt_id",cp.path("original_attempt_id"),"cause",cause,"boundary","COMPLETE_NATIVE_SEMANTIC_STAGE","parse_calls",0));
            finish(bundle,inputs,Json.read(attempt.resolve("measurements.json"),16L<<20));
        }catch(Exception e){failed(e);throw e;}
    }
    /** Existing complete-stage binding checks, without starting any subsequent role. */
    static JsonNode verifyCheckpoint(Path project,Path attempt,JsonNode currentRequestBinding)throws Exception {
        safeOwned(project,attempt);JsonNode cp=Json.read(attempt.resolve("checkpoint.json"),checkpointMetadataCap()),inputs=Json.read(attempt.resolve("input-bindings.json"),16L<<20);
        if(!cp.path("boundary").asText().equals("COMPLETE_NATIVE_SEMANTIC_STAGE")||!cp.path("request_binding").equals(currentRequestBinding)||!cp.path("input_bindings_sha256").asText().equals(Keys.hash(inputs)))throw new IOException("CHECKPOINT_BINDING_CHANGED");
        if(Files.exists(attempt.resolve("package"))||!members(attempt.resolve("stage")).equals(Set.of("semantic/bundle.json")))throw new IOException("RESUME_REQUIRES_EXACT_CLOSED_STAGE_NO_PARTIAL_ROLE_REUSE");
        storage(project,"check",attempt.resolve("stage"),null);verifyBinding(attempt.resolve("stage"),cp.path("semantic_member"));return cp;
    }
    void finish(ObjectNode b,JsonNode inputs,JsonNode productionMeasurements)throws Exception {
        viewPackage=SourceView.active(b);
        String analysis=b.path("analysis").path("analysis_id").asText(),binding=ProcessAccounting.catalog(b).path("implementation_configuration").path("host_binding").asText();
        long start=System.nanoTime(),before=disk;for(int i=1;i<5;i++)member(i,PackageRoles.projection(i,b,inputs));phase(phases,"role_production",start,0,disk-before);
        start=System.nanoTime();ProcessAccounting.validate(b);phase(phases,"process_completion_validation",start,0,0);
        start=System.nanoTime();long read=0;for(int i=0;i<5;i++){var actual=Json.compareStream(stage.resolve(PackageRoles.ROLES.get(i).path()),PackageRoles.projection(i,b,inputs),MEMBER_CAP);JsonNode recorded=artifacts.get(i);if(actual.bytes()!=recorded.path("byte_length").asLong()||!actual.sha256().equals(recorded.path("sha256").asText()))throw new IOException("POST_WRITE_BINDING_CHANGED");read+=actual.bytes();}phase(phases,"typed_wire_role_readback",start,read,0);
        ArrayNode gates=Json.arr();for(String gate:PackageRoles.GATES)gates.add(Json.obj("gate_id",gate,"status","SATISFIED","evidence_refs",Json.arr("gate-records.json:"+gate)));
        Json.writeNew(attempt.resolve("gate-records.json"),Json.obj("attempt_id",attemptId,"validator_binding",binding,"validation_subjects",PackageRoles.bindings(artifacts),"checks",gates,"native_intake","NOT_EXECUTED"));
        start=System.nanoTime();before=disk;ObjectNode integrity=PackageRoles.wrapper(5,analysis);integrity.setAll(Json.obj("validator_binding",binding,"validation_subjects",PackageRoles.bindings(artifacts),"gate_results",gates,"result","SATISFIED","actual_intake_status","NOT_EXECUTED"));member(5,integrity);phase(phases,"integrity_report",start,0,disk-before);
        // PRE_INDEX cutoff. Execution/telemetry sealing belongs to the external receipt measurements.
        start=System.nanoTime();before=disk;ArrayNode outcomes=unitOutcomes(b);
        ObjectNode execution=PackageRoles.wrapper(6,analysis);execution.setAll(Json.obj("attempt_id",attemptId,"input_binding_sha256",Keys.hash(inputs),"implementation_binding_ids",Json.arr(binding,ProcessAccounting.catalog(b).path("implementation_configuration").path("worker_binding")),"production_outcome",ProcessAccounting.mode(b).equals("FULL")?"COMPLETED":"COMPLETED_WITH_EXPLICIT_LOSS","qualification_scope","R13_BOUNDED_SOURCE_PACKAGE; M6_NOT_QUALIFIED","unit_outcomes",outcomes,"semantic_artifact_bindings",PackageRoles.bindings(artifacts),"actual_intake_status","NOT_EXECUTED"));member(6,execution);
        ObjectNode telemetry=PackageRoles.wrapper(7,analysis);telemetry.setAll(Json.obj("attempt_id",attemptId,"measurement_status","PARTIAL","measurement_cutoff","PRE_INDEX","phase_records",phases,"process_records",processRecords(),"resource_limits",limits(),"measurement_limitations",limitations()));member(7,telemetry);phase(post,"execution_telemetry_sealing",start,0,disk-before);
        start=System.nanoTime();ArrayNode sorted=Json.arr();List<JsonNode> rows=new ArrayList<>();artifacts.forEach(rows::add);rows.sort(Comparator.comparing(a->a.path("role").asText()));rows.forEach(sorted::add);
        ObjectNode index=Json.obj("format_version","javascript-semantic-package-r2","analysis_id",analysis,"bundle_schema_version",b.path("analysis").path("schema_version"),"identity_version","javascript-id-v1-rc1","profile_id",b.path("analysis").path("active_profiles").get(0),"input_binding_sha256",Keys.hash(inputs),"artifacts",sorted);before=disk;write(stage.resolve("package-index.json"),index);phase(post,"index_construction",start,0,disk-before);checkStop("INDEX");
        start=System.nanoTime();JsonNode qualification=storage(project,"qualify",attempt,null);Json.writeNew(attempt.resolve("storage-qualification.json"),qualification);verifyFiles(project,stage,index);phase(post,"index_storage_validation",start,disk,0);
        Json.writeNew(attempt.resolve("validated-"+attemptId+".json"),Json.obj("status","VALIDATED","attempt_id",attemptId,"package_index_sha256",Hashing.sha256HexOfFile(stage.resolve("package-index.json"))));
        start=System.nanoTime();checkStop("PUBLISH");storage(project,"publish",stage,attempt.resolve("package"));phase(post,"no_clobber_publication",start,0,0);checkStop("RECEIPT");
        start=System.nanoTime();JsonNode verified=verifyFiles(project,attempt.resolve("package"),index);phase(post,"fresh_published_verification",start,disk,0);
        ObjectNode receipt=Json.obj("format_version","javascript-publication-receipt-r2","attempt_id",attemptId,"analysis_id",analysis,"package_index_sha256",verified.path("package_index_sha256"),"published_members_digest",verified.path("published_members_digest"),"publication_status","PUBLISHED","verification_policy_id",POLICY,"publisher_binding",binding,"verified_obligations",Json.arr(),"post_index_measurements",Json.obj("measurement_status","PARTIAL","phase_records",post,"process_records",processRecords(),"measurement_limitations",limitations()));
        for(String obligation:List.of("EXACT_INDEX_DIGEST","EXACT_MEMBER_LIST_DIGESTS","REGULAR_PATH_LINK_POLICY","NO_CLOBBER_PUBLICATION","FRESH_PUBLISHED_BYTES_STATE"))((ArrayNode)receipt.path("verified_obligations")).add(Json.obj("obligation_id",obligation,"status","SATISFIED","evidence_locator",obligation.equals("NO_CLOBBER_PUBLICATION")?"storage-qualification.json":"package-index.json:"+verified.path("package_index_sha256").asText()));
        write(attempt.resolve("publication-receipt.json"),receipt);
        Json.writeNew(attempt.resolve("package-result.json"),Json.obj("status","PUBLISHED","attempt_id",attemptId,"aggregate_package_bytes_including_index_receipt",disk,"package_cap_bytes",PACKAGE_CAP,"artifact_cap_bytes",MEMBER_CAP,"native_intake","NOT_EXECUTED","m6","NOT_QUALIFIED","production_measurements_path","measurements.json"));
    }
    static ArrayNode unitOutcomes(JsonNode b) {
        ArrayNode outcomes=Json.arr();
        for(JsonNode p:NativeFinalization.payloads(b))if(p.path("payload_kind").asText().equals("SOURCE_SEMANTICS")) {
            if(p.path("parse_units").isEmpty())outcomes.add(Json.obj("inventory_anchor",p.path("source_file_id"),"outcome","COMPLETED_WITH_EXPLICIT_LOSS","cause_code","NO_ADMITTED_NATIVE_UNIT","diagnostic_ids",ProcessAccounting.find(b.path("source_files"),p.path("source_file_id").asText()).path("diagnostic_ids")));
            for(JsonNode u:p.path("parse_units")){String status=u.path("parse_status").asText();ObjectNode row=Json.obj("parse_unit_id",u.path("id"),"outcome",status.equals("PARSED_FULL")&&u.path("coverage_complete").asBoolean()?"COMPLETED":status.equals("PARSED_FAILED")?"FAILED":"COMPLETED_WITH_EXPLICIT_LOSS","diagnostic_ids",u.path("diagnostic_ids"));if(!row.path("outcome").asText().equals("COMPLETED"))row.put("cause_code",status.equals("PARSED_FULL")?"EXPLICIT_COVERAGE_LOSS":status);outcomes.add(row);}
        }return outcomes;
    }
    void productionPhases(JsonNode measurements) {
        for(JsonNode p:measurements) {
            if(p.path("nested_phases").asBoolean())continue; // parent totals stay in measurements, never added to their children
            if(p.has("elapsed_ns"))phases.add(Json.obj("phase",p.path("phase"),"status","MEASURED","elapsed_ms",p.path("elapsed_ns").asLong()/1_000_000));
            else if(p.has("host_phase_elapsed_ms"))phases.add(Json.obj("phase",p.path("phase"),"status","MEASURED","elapsed_ms",p.path("host_phase_elapsed_ms"),"logical_bytes_read",p.path("worker").path("output_bytes"),"logical_bytes_written",p.path("worker").path("source_bytes")));
        }
        phases.add(Json.obj("phase","binding_and_uninstrumented_host_setup","status","NOT_MEASURED","cause_code","EXTERNAL_LAUNCHER_TOTAL_INCLUDES_GAPS"));
    }
    static JsonNode schema(Path project,JsonNode bundle)throws IOException{return SourceView.schema(project,SourceView.active(bundle));}
    static JsonNode schema(Path project)throws IOException{return Json.read(project.resolve("src/main/resources/contracts/rc1/javascript-bundle-0.1.0-rc1.schema.json"),1048576);}
    static Set<String> members(Path dir)throws IOException{Set<String> names=new TreeSet<>();try(var paths=Files.walk(dir)){for(Path p:paths.toList())if(!Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS))names.add(dir.relativize(p).toString().replace('\\','/'));}return names;}
    static void verifyBinding(Path dir,JsonNode a)throws IOException {
        String path=Json.str(a,"path");if(path.contains("\\")||path.contains(":")||path.startsWith("/")||Arrays.stream(path.split("/",-1)).anyMatch(s->s.isEmpty()||s.equals(".")||s.equals("..")))throw new IOException("UNSAFE_PACKAGE_PATH");Path file=dir.resolve(path);
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(file)||Files.size(file)!=Json.integer(a,"byte_length",MEMBER_CAP)||!Hashing.sha256HexOfFile(file).equals(Json.str(a,"sha256")))throw new IOException("MEMBER_BYTE_BINDING:"+path);
    }
    static JsonNode verifyFiles(Path project,Path dir,JsonNode index)throws Exception {
        storage(project,"check",dir,null);Json.keys(index,"format_version","analysis_id","bundle_schema_version","identity_version","profile_id","input_binding_sha256","artifacts");
        if(!index.path("format_version").asText().equals("javascript-semantic-package-r2")||!Set.of(DevelopmentAnalysis.SCHEMA,SourceView.SCHEMA).contains(index.path("bundle_schema_version").asText())||!index.path("identity_version").asText().equals("javascript-id-v1-rc1")||!index.path("profile_id").asText().equals(index.path("bundle_schema_version").asText().equals(SourceView.SCHEMA)?SourceView.PROFILE:DevelopmentAnalysis.PROFILE)||index.path("artifacts").size()!=8)throw new IOException("PACKAGE_VERSION_ROLE_COUNT");
        Set<String> roles=new HashSet<>(),paths=new TreeSet<>(Set.of("package-index.json"));String previous="";long bytes=Files.size(dir.resolve("package-index.json"));
        for(JsonNode a:index.path("artifacts")){Json.keys(a,"role","path_key","path","byte_length","sha256","format_version");var r=PackageRoles.role(Json.str(a,"role"));if(r.name().compareTo(previous)<=0||!roles.add(r.name())||!a.path("path").asText().equals(r.path())||!a.path("path_key").asText().equals(r.key())||!a.path("format_version").asText().equals(roleVersion(r,index.path("bundle_schema_version").asText().equals(SourceView.SCHEMA)))||!paths.add(r.path()))throw new IOException("ROLE_DISPATCH_OR_ORDER");previous=r.name();verifyBinding(dir,a);bytes+=a.path("byte_length").asLong();}
        if(!paths.equals(members(dir))||bytes>PACKAGE_CAP)throw new IOException("EXACT_PACKAGE_MEMBERSHIP_OR_CAP");Json.Written indexBytes=Json.compareStream(dir.resolve("package-index.json"),index,MEMBER_CAP);
        ArrayNode list=Json.arr();for(String path:paths){if(path.equals("package-index.json"))list.add(Json.obj("path",path,"byte_length",indexBytes.bytes(),"sha256",indexBytes.sha256()));else for(JsonNode a:index.path("artifacts"))if(a.path("path").asText().equals(path))list.add(Json.obj("path",path,"byte_length",a.path("byte_length"),"sha256",a.path("sha256")));}
        return Json.obj("package_index_sha256",indexBytes.sha256(),"published_members_digest",Keys.hash(list),"package_bytes",bytes);
    }
}
