package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.jsparser.common.Hashing;

/** Parser CLI. Inputs are read as bytes; no subject module, loader or configuration runs. */
public final class Main {
    private Main() {}
    public static void main(String[] args)throws Exception {
        if(args.length<3)throw new IllegalArgumentException("Usage: Main <project-dir> <oracle|parser-owned-input-manifest.json> <new-output-dir> [--coupling]");
        Path project=Path.of(args[0]).toAbsolutePath().normalize(),destination=Path.of(args[2]).toAbsolutePath().normalize();
        if(Files.exists(destination))throw new FileAlreadyExistsException("Refusing to overwrite development output: "+destination);
        Path node=Path.of(System.getProperty("jsparser.node",project.resolve(".runtime/node-v24.21.0-win-x64/node.exe").toString()));
        ProjectInventory discovered=null;
        List<DevelopmentAnalysis.Input> inputs=new ArrayList<>();String repository,revision;
        if(args[1].equals("oracle")) {
            repository="document-example:javascript-composed-oracle-r2";revision="document-defined-input-r2";
            for(String name:List.of("lib.js","main.js","legacy.cjs","Widget.vue"))inputs.add(new DevelopmentAnalysis.Input(name,Files.readAllBytes(project.resolve("src/test/resources/oracle").resolve(name)),name.endsWith(".cjs")?"COMMONJS":"MODULE",false,"."));
        } else {
            Path manifest=Path.of(args[1]).toAbsolutePath().normalize();JsonNode request=Json.read(manifest,ResourceLimits.manifest());
            if(SourceView.projectRoute(request)){
                try {discovered=new ProjectInventory(manifest);}catch(Exception failure){Files.createDirectory(destination);Json.writeNew(destination.resolve("development-result.json"),Json.obj("status","PROJECT_DISCOVERY_FAILED","reason",failure.toString(),"request_sha256",Hashing.sha256HexOfFile(manifest),"semantic_success",false,"publication","NOT_PUBLISHED","snapshot_claim","NONE","subject_execution","NOT_EXECUTED"));throw failure;}
                repository=Json.str(request,"repository_key");revision=Json.str(request,"revision");
            }
            else {Json.keys(request,"repository_key","revision","input_root","files");
            Path inputRoot=Path.of(request.path("input_root").asText()).toRealPath();repository=Json.str(request,"repository_key");revision=Json.str(request,"revision");long bytes=0;
            for(JsonNode file:request.path("files")) {
                Json.keys(file,"path","source_path","sha256","goal","jsx","base");Path source=WorkerSession.regular(inputRoot,Json.str(file,"source_path"));
                if(Files.size(source)>ResourceLimits.inputFile()||(bytes+=Files.size(source))>ResourceLimits.inputCollection())throw new IllegalArgumentException("DECLARED_COLLECTION_INPUT_CAP");byte[] raw=Files.readAllBytes(source);
                if(!Hashing.sha256Hex(raw).equals(Json.str(file,"sha256")))throw new IllegalArgumentException("INPUT_MANIFEST_HASH");inputs.add(new DevelopmentAnalysis.Input(Json.str(file,"path"),raw,Json.str(file,"goal"),file.path("jsx").asBoolean(),Json.str(file,"base")));
            }
        }
        }
        boolean packageRequested=Arrays.asList(args).contains("--package")||Arrays.asList(args).contains("--checkpoint");
        ObjectNode packageBinding=packageRequested?PackageInput.capture(project,args[1]):null;
        var analyzer=new DevelopmentAnalysis(project,node).withoutTransientTrace();
        if(packageRequested)analyzer.recoverable(RecoverySnapshot.location(destination),packageBinding);
        try {
        var output=discovered==null?analyzer.analyze(repository,revision,inputs):analyzer.analyze(discovered);
        // analyze returns after its final ordering; releasing trace lists does not mutate the bundle.
        output=analyzer.releaseTransientTrace(output);ObjectNode bundle=output.bundle();
        if(bundle.path("entities").isEmpty()) {
            boolean attempted=false;for(JsonNode file:bundle.path("source_files"))if(!file.path("parse_status").asText().equals("NOT_ATTEMPTED"))attempted=true;
            String status=attempted?"NATIVE_PARSE_FAILED":"NATIVE_PARSE_NOT_ATTEMPTED";
            Files.createDirectory(destination);
            Json.writeNew(destination.resolve("source-inventory.json"),Json.obj("source_files",bundle.path("source_files"),"extensions",bundle.path("extensions"),"diagnostics",bundle.path("diagnostics"),"coverage",bundle.path("coverage")));
            Json.writeNew(destination.resolve("input-bindings.json"),output.inputBindings());Json.writeNew(destination.resolve("measurements.json"),output.measurements());
            Json.writeNew(destination.resolve("development-result.json"),Json.obj("status",status,"publication","NOT_PUBLISHED","semantic_success",false,"original_m1","NOT_CLAIMED","m6","NOT_QUALIFIED","native_intake","NOT_EXECUTED"));
            throw new IllegalStateException(status+": evidence retained; no successful native bundle");
        }
        long validationStart=System.nanoTime();if(output.checked()==null)NativeValidation.validate(bundle,PackageDelivery.schema(project,bundle));long validationNs=System.nanoTime()-validationStart;
        if(Arrays.asList(args).contains("--package") || Arrays.asList(args).contains("--checkpoint")) {
            output.measurements().add(Json.obj("phase","native_validation","elapsed_ns",validationNs));
            if(!packageBinding.equals(PackageInput.capture(project,args[1])))throw new IllegalArgumentException("INPUT_CHANGED_DURING_ANALYSIS");
            new PackageDelivery(project,destination,Arrays.asList(args).contains("--checkpoint")?"CHECKPOINT":"").produce(output,packageBinding);return;
        }
        // No accepted result is exposed until every check has succeeded. This is private development output, not C32 publication.
        Files.createDirectory(destination);
        Json.Written canonical;
        try {
            long serializationStart=System.nanoTime();
            canonical=Json.writeNewBounded(destination.resolve("bundle.json.part"),bundle,WorkerSession.JOB_CAP);
            if(output.checked()!=null)output.checked().check(bundle,canonical,PackageDelivery.schema(project,bundle),DevelopmentAnalysis.hostBinding(project));
            long serializationNs=System.nanoTime()-serializationStart;
            ObjectNode sidecar=args.length==4&&args[3].equals("--coupling")?CouplingEvidence.create(bundle,canonical.sha256()):null;
            if(sidecar!=null)Json.writeNewBounded(destination.resolve("coupling-evidence.json.part"),sidecar,WorkerSession.JOB_CAP-canonical.bytes());
            Files.move(destination.resolve("bundle.json.part"),destination.resolve("bundle.json"));
            if(sidecar!=null)Files.move(destination.resolve("coupling-evidence.json.part"),destination.resolve("coupling-evidence.json"));
            Json.writeNew(destination.resolve("input-bindings.json"),output.inputBindings());
            output.measurements().add(Json.obj("phase","validation_serialization","validation_ns",validationNs,"serialization_ns",serializationNs,"canonical_bytes",canonical.bytes(),"java_peak_rss","UNAVAILABLE_WITHOUT_OS_LAUNCHER","aggregate_peak_rss","UNAVAILABLE_WITHOUT_OS_LAUNCHER"));
            Json.writeNew(destination.resolve("measurements.json"),output.measurements());
            Json.writeNew(destination.resolve("development-result.json"),Json.obj("status","VALIDATED_DEVELOPMENT_BUNDLE","publication","NOT_PUBLISHED","bundle_sha256",canonical.sha256(),"subject_execution","NOT_EXECUTED","native_intake","NOT_EXECUTED","original_m1","NOT_CLAIMED","m6","NOT_QUALIFIED"));
        } catch(Exception failure) {Json.writeNew(destination.resolve("UNCOMMITTED.json"),Json.obj("reason",failure.toString()));throw failure;}
        System.out.println("VALIDATED_DEVELOPMENT_BUNDLE "+canonical.sha256()+" "+canonical.bytes()+" bytes");
        } finally {analyzer.closeGraph();}
    }
}
