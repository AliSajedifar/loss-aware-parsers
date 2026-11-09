package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.jsparser.common.Hashing;
import org.jsparser.source.SourceDocument;

/** One owned Node process per phase batch. No stream or fallback transport. */
public final class WorkerSession {
    public static final String PROTOCOL="javascript-worker-file-r4", PROJECTION="javascript-worker-file-projection-r3";
    public static final long JOB_CAP=ResourceLimits.bytes("handoff_bytes",256L<<20), RECORD_CAP=ResourceLimits.value("record_bytes",16L<<20,Integer.MAX_VALUE-1);
    static final String VIEW_PROTOCOL="javascript-worker-file-source-view-v1";
    private boolean sourceViews;
    void sourceViews(){sourceViews=true;}
    private final Path project, node;
    private final int phaseMs;
    private Process active;
    private volatile boolean stopped;
    private void checkStopped() throws InterruptedException { if(stopped || Thread.currentThread().isInterrupted())throw new InterruptedException("WORKER_STOPPED_NO_NEXT_WORK"); }
    public WorkerSession(Path project, Path node) { this(project,node,ResourceLimits.phaseMs()); }
    public WorkerSession(Path project, Path node,int phaseMs) {
        this.project=project.toAbsolutePath().normalize(); this.node=node.toAbsolutePath().normalize();
        if(phaseMs<1||phaseMs>ResourceLimits.phaseMs())throw new IllegalArgumentException("PHASE_LIMIT");this.phaseMs=phaseMs;
    }
    public record Input(String key, String fileId, String contextId, String regionId, String parseUnitId, String text, String goal, boolean jsx,byte[] original,int decodedOffset,JsonNode sourceMap,JsonNode sourceView) {
        public Input(String key,String fileId,String contextId,String regionId,String parseUnitId,String text,String goal,boolean jsx,byte[] original,int decodedOffset,JsonNode sourceMap){this(key,fileId,contextId,regionId,parseUnitId,text,goal,jsx,original,decodedOffset,sourceMap,null);}
        public Input(String key,String fileId,String contextId,String regionId,String parseUnitId,String text,String goal,boolean jsx,byte[] original,int decodedOffset){this(key,fileId,contextId,regionId,parseUnitId,text,goal,jsx,original,decodedOffset,null);}
        public Input(String key,String fileId,String contextId,String regionId,String parseUnitId,String text,String goal,boolean jsx){this(key,fileId,contextId,regionId,parseUnitId,text,goal,jsx,text.getBytes(StandardCharsets.UTF_8),0);}
        public Input {original=original.clone();}
        @Override public byte[] original(){return original.clone();}
    }
    public record Result(Path job, ObjectNode request, JsonNode completion, List<JsonNode> lines, long elapsedMs, long handoffReadNs) {}
    public String binding() throws IOException {
        Path worker=project.resolve("worker"); List<String> names=new ArrayList<>();
        for (String sub:List.of("src","node_modules")) try(var files=Files.walk(worker.resolve(sub))) {
            for(Path p:files.toList()) {
                if(Files.isSymbolicLink(p)) throw new IOException("Worker artifact symlink");
                if(Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)) names.add(worker.relativize(p).toString().replace('\\','/'));
            }
        }
        names.addAll(List.of("package.json","package-lock.json")); Collections.sort(names);
        StringBuilder material=new StringBuilder();
        for(String name:names) material.append(name).append('\0').append(Hashing.sha256HexOfFile(worker.resolve(name))).append('\n');
        material.append("node\0").append(Hashing.sha256HexOfFile(node)).append('\n');
        return Hashing.sha256Hex(material.toString());
    }
    static long runCalls;
    static boolean silenceUnknown(long now,long last,long interval){return now-last>interval;}
    public Result run(String phase, String mode, List<Input> inputs) throws Exception {
        runCalls++;
        checkStopped();
        if (inputs.isEmpty()) throw new IllegalArgumentException("Empty batch is not analysis");
        Files.createDirectories(project.resolve("jobs"));
        Path job=Files.createTempDirectory(project.resolve("jobs"),"r3-");
        privateDirectory(job,project);
        ObjectNode limits=Json.obj("manifest_bytes",ResourceLimits.manifest(),"record_bytes",RECORD_CAP,"job_bytes",JOB_CAP,"stderr_bytes",ResourceLimits.logBytes(),"phase_ms",phaseMs);
        ArrayNode units=Json.arr(); Set<String> allowed=new TreeSet<>(); long inputBytes=0;
        for(int i=0;i<inputs.size();i++) {
            checkStopped(); Input input=inputs.get(i); byte[] bytes=input.text().getBytes(StandardCharsets.UTF_8); inputBytes+=bytes.length;
            SourceDocument original=input.sourceView()==null?SourceDocument.decode(input.fileId(),input.original(),"UTF-8"):SourceView.restore(input.sourceView()).document(input.fileId());
            if(input.sourceView()!=null&&!Arrays.equals(input.original(),original.originalBytes()))throw new IOException("VIEW_TRANSPORT_CUSTODY");
            if(input.sourceMap()!=null){DevelopmentAnalysis.verifyMap(input.sourceMap(),original);if(!input.sourceMap().path("virtual_text").asText().equals(input.text()))throw new IOException("MAP_TEXT");}
            else if(input.decodedOffset()<0||input.decodedOffset()+input.text().length()>original.text().length()||!original.text().substring(input.decodedOffset(),input.decodedOffset()+input.text().length()).equals(input.text()))throw new IOException("UNACCEPTED_SOURCE_MAP");
            String originalName="original-"+i+".bytes";Files.write(job.resolve(originalName),input.original(),StandardOpenOption.CREATE_NEW);inputBytes+=input.original().length;
            if(inputBytes>JOB_CAP) throw new IOException("INPUT_CAP");
            String name="input-"+i+".utf8"; Files.write(job.resolve(name),bytes,StandardOpenOption.CREATE_NEW);
            ObjectNode unit=Json.obj("unit_key",input.key(),"file_id",input.fileId(),"context_id",input.contextId(),"region_id",input.regionId(),"parse_unit_id",input.parseUnitId(),
                    "blob",Json.obj("path",name,"byte_length",bytes.length,"sha256",Hashing.sha256Hex(bytes),"utf16_length",input.text().length()),
                    "syntax_profile",Json.obj("goal",input.goal(),"jsx",input.jsx()),
                    "original_blob",Json.obj("path",originalName,"byte_length",input.original().length,"sha256",original.contentHash()),
                    "file_binding",Json.obj("file_id",input.fileId(),"original_sha256",original.contentHash(),"decoded_utf8_sha256",Hashing.sha256Hex(original.canonicalUtf8Bytes()),"decoded_utf8_bytes",original.canonicalUtf8Bytes().length,"decoded_utf16_units",original.text().length(),"decoder_profile_id","STRICT_UTF8_BOM_AWARE_V1","coordinate_profile_id","ORIGINAL_BYTES_SCALAR_COLUMNS_V1"),
                    "accepted_anchor_map",input.sourceMap()!=null?SourceMaps.anchor(original,input.sourceMap(),input.regionId()):Json.obj("kind","CONTIGUOUS","region_id",input.regionId(),"decoded_start_utf16",input.decodedOffset(),"decoded_end_utf16",input.decodedOffset()+input.text().length()));
            if(input.sourceView()!=null){unit.set("admitted_blob",unit.remove("original_blob"));unit.set("view_binding",input.sourceView().path("view_sha256"));ObjectNode binding=(ObjectNode)unit.path("file_binding");binding.set("admitted_sha256",binding.remove("original_sha256"));}units.add(unit);
            allowed.addAll(List.of(input.fileId(),input.contextId(),input.regionId(),input.parseUnitId()));
        }
        ObjectNode request=Json.obj("protocol_version",sourceViews?VIEW_PROTOCOL:PROTOCOL,"projection_version",PROJECTION,"phase",phase,"mode",mode,
                "worker_binding_id",binding(),"profile_id",sourceViews?SourceView.PROFILE:"JAVASCRIPT_NATIVE_MONOLITH_V1_RC1","allowed_host_refs",allowed,"units",units,"limits",limits);
        byte[] raw=Json.bytes(request); if(raw.length>ResourceLimits.manifest()) throw new IOException("MANIFEST_CAP");
        // Deliberately parse our serialized bytes with the strict external codec before launching.
        validateRequest(Json.parse(raw));
        Path manifest=job.resolve("request.json"); Files.write(manifest,raw,StandardOpenOption.CREATE_NEW);
        String digest=Hashing.sha256Hex(raw); long start=System.nanoTime();
        ProcessBuilder builder=new ProcessBuilder(node.toString(),"--max-old-space-size="+ResourceLimits.nodeMiB(),project.resolve("worker/src/worker.mjs").toString(),manifest.toString(),digest,Base64.getEncoder().encodeToString(Json.bytes(limits)));
        builder.directory(job.toFile()); Map<String,String> inherited=System.getenv(); builder.environment().clear();
        for(String key:List.of("SystemRoot","WINDIR")) if(inherited.containsKey(key)) builder.environment().put(key,inherited.get(key));
        builder.environment().put("TEMP",job.toString()); builder.environment().put("TMP",job.toString());
        Thread cancellation=new Thread(this::cancel,"owned-node-cancellation");
        Runtime.getRuntime().addShutdownHook(cancellation);
        try {
            synchronized(this) { checkStopped(); if(active!=null) throw new IllegalStateException("One active worker only"); active=builder.start(); }
            try(var stdout=new BoundedDiagnostics(active.getInputStream(),job.resolve("stdout.log"),ResourceLimits.logBytes());var stderr=new BoundedDiagnostics(active.getErrorStream(),job.resolve("stderr.log"),ResourceLimits.logBytes())){
            var progress=new VerifiedProgress(job,inputs.size());long lastProgress=start;boolean silenceReported=false;
            while(!active.waitFor(25,TimeUnit.MILLISECONDS)) {
                if(Thread.currentThread().isInterrupted()) throw new InterruptedException("Analysis cancelled");
                if(progress.advance()){lastProgress=System.nanoTime();ResourceLimits.progress("worker_"+job.getFileName(),progress.units);}
                if(!silenceReported&&silenceUnknown(System.nanoTime()/1_000_000,lastProgress/1_000_000,phaseMs)){System.err.println("WORKER_SILENCE_INCONCLUSIVE "+job);silenceReported=true;}
                HeapHealth.check();
                stdout.check();stderr.check();
                if(directoryBytes(job)>JOB_CAP) throw new IOException("JOB_CAP");
            }
            stdout.finish();stderr.finish();
            if(active.exitValue()!=0) throw new IOException("WORKER_EXIT_"+active.exitValue()+": "+Files.readString(job.resolve("stderr.log")));
            long readStart=System.nanoTime();
            checkStopped(); Result accepted=accept(job,request,digest,active.exitValue());
            return new Result(job,request,accepted.completion,accepted.lines,(System.nanoTime()-start)/1_000_000,System.nanoTime()-readStart);
            }
        } catch(Exception failure) {
            cancel();
            Json.writeNew(job.resolve("failure.json"),Json.obj("status","UNCOMMITTED","reason_code",failure.toString(),"request_sha256",digest));
            throw failure;
        } finally { synchronized(this) { active=null; } try{Runtime.getRuntime().removeShutdownHook(cancellation);}catch(IllegalStateException shuttingDown){} }
    }
    public synchronized void cancel() {
        stopped=true;
        if(active!=null && active.isAlive()) {
            active.descendants().forEach(ProcessHandle::destroyForcibly); active.destroyForcibly();
            try { active.waitFor(5,TimeUnit.SECONDS); } catch(InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }
    private static long size(Path p) throws IOException { return Files.exists(p)?Files.size(p):0; }
    /** Progress is provisional: a new completed-unit prefix must match bytes actually on disk.
     * Final acceptance still independently checks the entire handoff and completion. */
    static final class VerifiedProgress {
        final Path job;final int expected;final MessageDigest hash=Hashing.digest();
        long observedSize,bytes,units;
        VerifiedProgress(Path job,int expected){this.job=job;this.expected=expected;}
        boolean advance()throws Exception {
            Path marker=job.resolve("progress.jsonl");long length=size(marker);
            if(length==observedSize||length==0)return false;
            if(length>ResourceLimits.manifest())throw new IOException("PROGRESS_CAP");
            byte[] raw=Files.readAllBytes(regular(job,"progress.jsonl"));int end=raw.length-1;
            while(end>=0&&raw[end]!='\n')end--;if(end<0)return false;
            int start=end-1;while(start>=0&&raw[start]!='\n')start--;
            JsonNode next=Json.parse(Arrays.copyOfRange(raw,start+1,end));
            Json.keys(next,"completed_units","result_byte_length","result_sha256");
            long count=Json.integer(next,"completed_units",expected),target=Json.integer(next,"result_byte_length",JOB_CAP);
            if(count<units||target<bytes)throw new IOException("PROGRESS_REGRESSION");
            observedSize=raw.length;if(count==units)return false;
            try(var input=new RandomAccessFile(regular(job,"result.jsonl").toFile(),"r")) {
                if(input.length()<target)throw new IOException("PROGRESS_TRUNCATION");input.seek(bytes);byte[] block=new byte[8192];
                while(bytes<target){int n=input.read(block,0,(int)Math.min(block.length,target-bytes));if(n<0)throw new IOException("PROGRESS_TRUNCATION");hash.update(block,0,n);bytes+=n;}
                if(target>0){input.seek(target-1);if(input.read()!='\n')throw new IOException("PROGRESS_FRAME");}
            }
            if(!HexFormat.of().formatHex(((MessageDigest)hash.clone()).digest()).equals(Json.str(next,"result_sha256")))throw new IOException("PROGRESS_HASH");
            units=count;return true;
        }
    }
    static void privateDirectory(Path path)throws IOException {
        privateDirectory(path,null);
    }
    static void privateDirectory(Path path,Path project)throws IOException {
        var acl=Files.getFileAttributeView(path,java.nio.file.attribute.AclFileAttributeView.class);
        if(acl!=null) {
            var entry=java.nio.file.attribute.AclEntry.newBuilder().setType(java.nio.file.attribute.AclEntryType.ALLOW).setPrincipal(Files.getOwner(path)).setPermissions(java.util.EnumSet.allOf(java.nio.file.attribute.AclEntryPermission.class)).setFlags(java.nio.file.attribute.AclEntryFlag.DIRECTORY_INHERIT,java.nio.file.attribute.AclEntryFlag.FILE_INHERIT).build();
            var entries=new ArrayList<>(List.of(entry));
            if(project!=null) {
                // A worker account may own the job, while the interactive user owns the project.
                // Keep project jobs usable by that owner without granting all local users access.
                var projectOwner=Files.getOwner(project,LinkOption.NOFOLLOW_LINKS);
                if(!projectOwner.equals(entry.principal())) {
                    var modify=java.util.EnumSet.allOf(java.nio.file.attribute.AclEntryPermission.class);
                    modify.removeAll(java.util.EnumSet.of(java.nio.file.attribute.AclEntryPermission.WRITE_ACL,java.nio.file.attribute.AclEntryPermission.WRITE_OWNER,java.nio.file.attribute.AclEntryPermission.DELETE_CHILD));
                    entries.add(java.nio.file.attribute.AclEntry.newBuilder(entry).setPrincipal(projectOwner).setPermissions(modify).build());
                }
            }
            acl.setAcl(entries);
        } else Files.setPosixFilePermissions(path,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
    }
    private static long directoryBytes(Path p) throws IOException {
        long total=0; try(var paths=Files.walk(p)) { for(Path f:paths.toList()) if(Files.isRegularFile(f)) total=Math.addExact(total,Files.size(f)); } return total;
    }
    public static void validateRequest(JsonNode r) {
        Json.keys(r,"protocol_version","projection_version","phase","mode","worker_binding_id","profile_id","allowed_host_refs","units","limits");
        if(!Set.of(PROTOCOL,VIEW_PROTOCOL).contains(r.path("protocol_version").asText()) || !PROJECTION.equals(r.path("projection_version").asText()) || !List.of("EXTRACT","ANALYZE_UNIT").contains(r.path("phase").asText()) || !List.of("SYNTAX_SMOKE","SEMANTIC").contains(r.path("mode").asText())) throw new IllegalArgumentException("REQUEST_BINDING");
        if(!r.path("profile_id").asText().equals(r.path("protocol_version").asText().equals(VIEW_PROTOCOL)?SourceView.PROFILE:"JAVASCRIPT_NATIVE_MONOLITH_V1_RC1")||!r.path("worker_binding_id").asText().matches("[0-9a-f]{64}"))throw new IllegalArgumentException("PROFILE_OR_ARTIFACT_BINDING");
        Set<String> names=new HashSet<>();
        if(!r.path("units").isArray() || r.path("units").isEmpty() || !r.path("allowed_host_refs").isArray()) throw new IllegalArgumentException("REQUEST_UNITS");
        for(JsonNode originalUnit:r.path("units")) {
            JsonNode u=originalUnit;
            if(u.has("admitted_blob")){
                if(!r.path("protocol_version").asText().equals(VIEW_PROTOCOL)||!u.path("view_binding").asText().matches("[0-9a-f]{64}")||u.has("original_blob"))throw new IllegalArgumentException("VIEW_TRANSPORT_BINDING");
                ObjectNode copy=u.deepCopy();copy.set("original_blob",copy.remove("admitted_blob"));copy.remove("view_binding");ObjectNode binding=(ObjectNode)copy.path("file_binding");if(binding.has("original_sha256"))throw new IllegalArgumentException("VIEW_TRANSPORT_RAW_BINDING");binding.set("original_sha256",binding.remove("admitted_sha256"));u=copy;
            }
            Json.keys(u,"unit_key","file_id","context_id","region_id","parse_unit_id","blob","syntax_profile","original_blob","file_binding","accepted_anchor_map");
            if(!names.add(Json.str(u,"unit_key"))) throw new IllegalArgumentException("DUPLICATE_UNIT");
            Json.keys(u.path("blob"),"path","byte_length","sha256","utf16_length");
            safeRelative(Json.str(u.path("blob"),"path")); Json.integer(u.path("blob"),"byte_length",JOB_CAP); Json.integer(u.path("blob"),"utf16_length",JOB_CAP);
            if(!u.path("blob").path("sha256").asText().matches("[0-9a-f]{64}")) throw new IllegalArgumentException("BLOB_DIGEST");
            Json.keys(u.path("original_blob"),"path","byte_length","sha256");safeRelative(Json.str(u.path("original_blob"),"path"));Json.integer(u.path("original_blob"),"byte_length",JOB_CAP);
            Json.keys(u.path("file_binding"),"file_id","original_sha256","decoded_utf8_sha256","decoded_utf8_bytes","decoded_utf16_units","decoder_profile_id","coordinate_profile_id");
            JsonNode anchor=u.path("accepted_anchor_map");
            if(!anchor.path("region_id").equals(u.path("region_id")))throw new IllegalArgumentException("ANCHOR_MAP_BINDING");
            if(anchor.path("kind").asText().equals("COMPOSITE")) {
                Json.keys(anchor,"kind","region_id","source_map_id","segments");int cursor=0;
                for(JsonNode part:anchor.path("segments")) {
                    boolean copied=part.path("kind").asText().equals("SOURCE");
                    if(copied)Json.keys(part,"kind","virtual_start_utf16","virtual_end_utf16","decoded_start_utf16","decoded_end_utf16");
                    else {Json.keys(part,"kind","virtual_start_utf16","virtual_end_utf16","reason_code");if(!part.path("kind").asText().equals("SYNTHETIC")||part.path("reason_code").asText().isBlank())throw new IllegalArgumentException("SYNTHETIC_REASON");}
                    int a=Math.toIntExact(Json.integer(part,"virtual_start_utf16",JOB_CAP)),b=Math.toIntExact(Json.integer(part,"virtual_end_utf16",JOB_CAP));
                    if(a!=cursor||b<a)throw new IllegalArgumentException("ANCHOR_PARTITION");cursor=b;
                    if(copied&&Json.integer(part,"decoded_end_utf16",JOB_CAP)-Json.integer(part,"decoded_start_utf16",JOB_CAP)!=b-a)throw new IllegalArgumentException("ANCHOR_COPY_LENGTH");
                }
                if(cursor!=u.path("blob").path("utf16_length").asInt())throw new IllegalArgumentException("ANCHOR_MAP_LENGTH");
            } else {
                Json.keys(anchor,"kind","region_id","decoded_start_utf16","decoded_end_utf16");
                if(!anchor.path("kind").asText().equals("CONTIGUOUS"))throw new IllegalArgumentException("ANCHOR_MAP_BINDING");
                long start=Json.integer(anchor,"decoded_start_utf16",JOB_CAP),end=Json.integer(anchor,"decoded_end_utf16",JOB_CAP);
                if(end-start!=u.path("blob").path("utf16_length").asLong())throw new IllegalArgumentException("ANCHOR_MAP_LENGTH");
            }
            Json.keys(u.path("syntax_profile"),"goal","jsx");
            if(!List.of("MODULE","SCRIPT","COMMONJS").contains(u.path("syntax_profile").path("goal").asText()) || !u.path("syntax_profile").path("jsx").isBoolean()) throw new IllegalArgumentException("SYNTAX_PROFILE");
        }
        JsonNode l=r.path("limits"); Json.keys(l,"manifest_bytes","record_bytes","job_bytes","stderr_bytes","phase_ms");
        long[] caps={ResourceLimits.manifest(),RECORD_CAP,JOB_CAP,ResourceLimits.logBytes(),ResourceLimits.phaseMs()}; int i=0;
        for(String k:List.of("manifest_bytes","record_bytes","job_bytes","stderr_bytes","phase_ms")) if(Json.integer(l,k,caps[i++])==0) throw new IllegalArgumentException("ZERO_LIMIT");
    }
    public static Path regular(Path job,String relative) throws IOException {
        safeRelative(relative); Path root=job.toRealPath(), p=job.toAbsolutePath().normalize();
        for(String part:relative.split("/")) { p=p.resolve(part); if(Files.isSymbolicLink(p)) throw new IOException("LINK_ESCAPE"); }
        if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS) || !p.toRealPath().startsWith(root)) throw new IOException("NOT_REGULAR_IN_ROOT");
        return p;
    }
    private static void safeRelative(String s) {
        if(!s.matches("[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*") || Arrays.stream(s.split("/")).anyMatch(p->p.equals(".")||p.equals(".."))) throw new IllegalArgumentException("UNSAFE_PATH");
    }
    public static Result accept(Path job,ObjectNode request,String digest,int exit) throws Exception {
        if(exit!=0) throw new IOException("NONZERO_EXIT");
        if(!Hashing.sha256Hex(Json.bytes(request)).equals(digest)) throw new IOException("REQUEST_DIGEST");
        validateRequest(request);
        JsonNode c=Json.read(regular(job,"completion.json"),ResourceLimits.manifest());
        Json.keys(c,"protocol_version","projection_version","request_sha256","phase","worker_binding_id","profile_id","result_byte_length","result_sha256","record_count","units","measurements");
        for(String k:List.of("protocol_version","projection_version","phase","worker_binding_id","profile_id")) if(!c.path(k).equals(request.path(k))) throw new IOException("COMPLETION_BINDING:"+k);
        if(!digest.equals(c.path("request_sha256").asText())) throw new IOException("COMPLETION_REQUEST");
        Map<String,Long> expected=new TreeMap<>(); for(JsonNode u:request.path("units")) expected.put(u.path("unit_key").asText(),0L);
        Map<String,Long> completed=new TreeMap<>();
        for(JsonNode u:c.path("units")) {
            Json.keys(u,"unit_key","record_count","transport_outcome","semantic_outcome","parse_outcome");
            String key=Json.str(u,"unit_key");
            if(!expected.containsKey(key) || completed.putIfAbsent(key,Json.integer(u,"record_count",JOB_CAP))!=null || !u.path("transport_outcome").asText().equals("COMPLETE") || !List.of("SYNTAX_OK","PROJECTED","PARTIAL","PARSE_FAILED","PARSE_RECOVERED").contains(u.path("semantic_outcome").asText())) throw new IOException("UNIT_COMPLETION");
            String parse=u.path("parse_outcome").asText(),semantic=u.path("semantic_outcome").asText();
            boolean extracting=request.path("phase").asText().equals("EXTRACT");
            if(extracting?!parse.equals("NOT_ATTEMPTED"):
                !(parse.equals("PARSED_FAILED")&&semantic.equals("PARSE_FAILED") || parse.equals("PARSED_PARTIAL")&&Set.of("PARSE_RECOVERED","PARTIAL").contains(semantic) || parse.equals("PARSED_FULL")&&Set.of("SYNTAX_OK","PROJECTED","PARTIAL").contains(semantic)))throw new IOException("PARSE_COMPLETION_STATE");
        }
        if(!expected.keySet().equals(completed.keySet())) throw new IOException("UNIT_MEMBERSHIP");
        Path result=regular(job,"result.jsonl");
        if(Files.size(result)!=Json.integer(c,"result_byte_length",JOB_CAP) || directoryBytes(job)>JOB_CAP) throw new IOException("RESULT_LENGTH_OR_JOB_CAP");
        MessageDigest hash=MessageDigest.getInstance("SHA-256"); List<RecordSlice> slices=new ArrayList<>();Map<String,List<RecordSlice>> byUnit=new HashMap<>();Set<String> diagnosed=new HashSet<>(); long consumed=0,recordOffset=0;
        long recordCap=request.path("limits").path("record_bytes").asLong(),jobCap=request.path("limits").path("job_bytes").asLong();
        try(InputStream in=Files.newInputStream(result)) {
            ByteArrayOutputStream line=new ByteArrayOutputStream(); byte[] block=new byte[8192]; int count;
            while((count=in.read(block))!=-1) {
                consumed+=count; if(consumed>jobCap) throw new IOException("RESULT_CAP");
                hash.update(block,0,count);
                int start=0;
                for(int i=0;i<count;i++)if(block[i]=='\n') {
                    if((long)line.size()+i-start>=recordCap)throw new IOException("RECORD_CAP");
                    line.write(block,start,i-start); start=i+1;
                    byte[] raw=line.toByteArray();JsonNode n=Json.parse(raw); line.reset();
                    Json.keys(n,"unit_key","channel","record"); String unit=Json.str(n,"unit_key");
                    if(!expected.containsKey(unit)) throw new IOException("UNKNOWN_UNIT");
                    validateLine(n,request.path("phase").asText());
                    expected.put(unit,expected.get(unit)+1);RecordSlice slice=new RecordSlice(recordOffset,raw.length,Hashing.sha256Hex(raw));slices.add(slice);byUnit.computeIfAbsent(unit,ignored->new ArrayList<>()).add(slice);recordOffset+=raw.length+1;
                    if(n.path("channel").asText().equals("DIAGNOSTIC_BATCH"))diagnosed.add(unit);
                }
                if((long)line.size()+count-start>=recordCap)throw new IOException("RECORD_CAP");
                line.write(block,start,count-start);
            }
            if(line.size()!=0) throw new IOException("TRUNCATED_LINE");
        }
        if(consumed!=c.path("result_byte_length").asLong() || !HexFormat.of().formatHex(hash.digest()).equals(c.path("result_sha256").asText()) || slices.size()!=Json.integer(c,"record_count",JOB_CAP) || !expected.equals(completed)) throw new IOException("RESULT_DIGEST_OR_COUNTS");
        // Parse failure is acceptable transport only when an actual diagnostic survives.
        for(JsonNode u:c.path("units")) if((List.of("PARSED_FAILED","PARSED_PARTIAL").contains(u.path("parse_outcome").asText()) || u.path("semantic_outcome").asText().equals("PARSE_FAILED")) && !diagnosed.contains(u.path("unit_key").asText())) throw new IOException("UNDIAGNOSED_PARSE_FAILURE");
        return new Result(job,request,c,new VerifiedLines(result,consumed,slices,byUnit),0,0);
    }
    private record RecordSlice(long offset,int length,String sha256) {}
    /** No accepted JSON tree is retained for the whole handoff. Each later read verifies its original bytes. */
    private static final class VerifiedLines extends AbstractList<JsonNode> {
        final Path path;final long length;final List<RecordSlice> slices;final Map<String,List<RecordSlice>> units;
        VerifiedLines(Path path,long length,List<RecordSlice> slices,Map<String,List<RecordSlice>> units){this.path=path;this.length=length;this.slices=List.copyOf(slices);this.units=units;}
        public int size(){return slices.size();}
        private RandomAccessFile open()throws IOException {Path checked=regular(path.getParent(),path.getFileName().toString());if(Files.size(checked)!=length)throw new IOException("ACCEPTED_HANDOFF_CHANGED");return new RandomAccessFile(checked.toFile(),"r");}
        private JsonNode read(RandomAccessFile file,RecordSlice slice)throws IOException {
            file.seek(slice.offset);byte[] raw=new byte[slice.length];file.readFully(raw);if(file.read()!='\n'||!Hashing.sha256Hex(raw).equals(slice.sha256))throw new IOException("ACCEPTED_RECORD_CHANGED");return Json.parse(raw);
        }
        public JsonNode get(int index){try(var file=open()){return read(file,slices.get(index));}catch(IOException e){throw new UncheckedIOException(e);}}
        List<JsonNode> unit(String key){List<JsonNode> rows=new ArrayList<>();try(var file=open()){for(RecordSlice slice:units.getOrDefault(key,List.of()))rows.add(read(file,slice));}catch(IOException e){throw new UncheckedIOException(e);}return rows;}
    }
    static List<JsonNode> unitLines(Result result,String key){return result.lines instanceof VerifiedLines disk?disk.unit(key):result.lines.stream().filter(l->l.path("unit_key").asText().equals(key)).toList();}
    private static void validateLine(JsonNode line,String phase) throws IOException {
        String channel=line.path("channel").asText(); JsonNode r=line.path("record");
        if(channel.equals("CANDIDATE_BATCH")) {
            if(!phase.equals("ANALYZE_UNIT")) throw new IOException("CANDIDATE_PHASE");
            Set<String> allowed=Set.of("observation_handle","family","observation_basis","anchor","owner_address","role_ordinal","requirement_refs","implicit_rule_id");
            r.fieldNames().forEachRemaining(k->{if(!allowed.contains(k))throw new IllegalArgumentException("CANDIDATE_FIELD");});
            for(String k:allowed) if(!k.equals("implicit_rule_id")&&!r.has(k)) throw new IOException("CANDIDATE_MISSING");
            return;
        }
        if(channel.equals("BLOCK_OBSERVATION_BATCH")) {
            if(!phase.equals("EXTRACT")) throw new IOException("BLOCK_PHASE");
            Json.keys(r,"observation_handle","block_kind","start_utf16","end_utf16","source_order_ordinal","basis","extraction_disposition"); return;
        }
        Json.keys(r,"record_kind","handle","value"); String kind=Json.str(r,"record_kind");
        Set<String> facts=Set.of("ENTITY","TYPE_DETAIL","EXECUTABLE_DETAIL","FIELD_DETAIL","LEXICAL_FACT","COMMENT_FACT","INVOCATION_SITE","SOURCE_RELATION","SCOPE_DETAIL","BINDING_DETAIL","DECLARATION","PATTERN","REFERENCE","CAPTURE","ORDERED_SEQUENCE","ARRAY_ELEMENT","PROPERTY_OCCURRENCE","MODULE_OCCURRENCE","STRUCTURAL_RELATION","LITERAL");
        boolean valid=switch(channel) {
            case "FACT_BATCH" -> phase.equals("ANALYZE_UNIT")&&facts.contains(kind);
            case "EVIDENCE_BATCH" -> kind.equals("EVIDENCE");
            case "DIAGNOSTIC_BATCH" -> kind.equals("DIAGNOSTIC");
            case "REGION_BATCH" -> phase.equals("EXTRACT")&&kind.equals("REGION_PROPOSAL");
            case "MAP_BATCH" -> phase.equals("EXTRACT")&&kind.equals("MAP_PROPOSAL");
            default -> false;
        };
        if(!valid) throw new IOException("CHANNEL_KIND_OR_PHASE");
    }
}
