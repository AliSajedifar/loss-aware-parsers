package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import org.jsparser.common.Hashing;

/** One shared source fixture, accepted after deserialization before negative mutations. */
class R13DeliveryTest {
    static final Path ROOT=TestSupport.root();static Path run,published,request,second;
    static ObjectNode bundle;static JsonNode bindings,requestBinding;static DevelopmentAnalysis.Output output;
    static final Map<String,String> SOURCE=new TreeMap<>(Map.of(
        "lib.js","export function twice(n) { return n+n; }",
        "main.js","import {twice} from './lib.js'; export const result=twice(2); unknownHost();",
        "view.vue","<template><p>hello</p></template><script>export default {};</script><style>p { color: red }</style>",
        "markup.ejs","<% function render(){ return 1; } render(); %><p>hello</p>",
        "markup.pug","p= unknownValue\n",
        "markup.dust","<script>const value=1;</script>{>header/}"));
    static Path inputs(String name)throws Exception {
        Path dir=Files.createDirectory(run.resolve(name));ArrayNode files=Json.arr();
        for(var e:SOURCE.entrySet()){Files.writeString(dir.resolve(e.getKey()),e.getValue());files.add(Json.obj("path",e.getKey(),"source_path",e.getKey(),"sha256",Hashing.sha256Hex(e.getValue()),"goal","MODULE","jsx",false,"base","."));}
        Path request=run.resolve(name+"-request.json");Json.writeNew(request,Json.obj("repository_key","r13:shared-representative","revision","source-defined","input_root",dir.toString(),"files",files));return request;
    }
    @BeforeAll static void setup()throws Exception {
        run=Files.createTempDirectory(ROOT.resolve("output"),"r13-test-");request=inputs("fresh-a");second=inputs("fresh-b");published=run.resolve("published");
        Main.main(new String[]{ROOT.toString(),request.toString(),published.toString(),"--package"});
        bundle=(ObjectNode)Json.readStream(published.resolve("package/semantic/bundle.json"),PackageDelivery.MEMBER_CAP);bindings=Json.read(published.resolve("input-bindings.json"),16L<<20);requestBinding=PackageInput.capture(ROOT,request.toString());
        NativeValidation.validate(bundle,PackageDelivery.schema(ROOT));
        output=new DevelopmentAnalysis.Output(bundle,Json.arr(),List.of(),List.of(),(ObjectNode)bindings);
        Json.writeNew(ROOT.resolve("target/test-output/r13/latest-test-run-"+run.getFileName()+".json"),Json.obj("path",run.toString(),"small_package",published.toString()));
    }
    @Test void actualEightRolesAndExternalReceiptValidate()throws Exception {
        assertEquals("PUBLISHED_VERIFIED",PackageReader.validate(ROOT,published,true).path("status").asText());
        assertEquals(9,PackageDelivery.members(published.resolve("package")).size());
        assertEquals("DEGRADED",bundle.path("analysis").path("achieved_mode").asText());
        assertTrue(bundle.path("invocation_sites").findValuesAsText("status").contains("RESOLVED_LOCAL"));
        JsonNode index=Json.read(published.resolve("package/package-index.json"),1048576);assertEquals(8,index.path("artifacts").size());
        assertFalse(Files.exists(published.resolve("package/publication-receipt.json")));
    }
    @Test void processUniverseAndFalseCompletionAreChecked()throws Exception {
        JsonNode catalog=ProcessAccounting.catalog(bundle);long count=0;for(JsonNode c:catalog.path("inventory_candidates"))if(c.path("observation_basis").asText().equals("CONTRACT_OBLIGATION"))count++;
        assertEquals(catalog.path("memberships").size()*2,count);
        assertFalse(bundle.path("diagnostics").findValuesAsText("code").contains("JS-R3-QUALIFICATION-INCOMPLETE"));
        ObjectNode bad=bundle.deepCopy();ArrayNode rows=(ArrayNode)ProcessAccounting.catalog(bad).path("inventory_candidates");Json.removeIf(rows,c->c.path("implicit_rule_id").asText().equals(ProcessAccounting.RULES.getFirst()));assertThrows(Exception.class,()->NativeValidation.validate(bad,PackageDelivery.schema(ROOT)));
        ObjectNode falseEvent=bundle.deepCopy();for(JsonNode e:falseEvent.path("coverage").path("events"))if(e.path("candidate").path("dimension").asText().equals("VALIDATION")){((ObjectNode)e).put("terminal_state","NOT_ATTEMPTED");break;}assertThrows(Exception.class,()->NativeValidation.validate(falseEvent,PackageDelivery.schema(ROOT)));
        ObjectNode falseEvidence=bundle.deepCopy();for(JsonNode e:ProcessAccounting.catalog(falseEvidence).path("evidence"))if(e.path("rule_id").asText().equals(ProcessAccounting.RULES.getLast())){((ObjectNode)e).put("description","SATISFIED without an actual check");break;}assertThrows(Exception.class,()->NativeValidation.validate(falseEvidence,PackageDelivery.schema(ROOT)));
        ObjectNode falseFull=bundle.deepCopy();((ObjectNode)falseFull.path("analysis")).put("achieved_mode","FULL");assertThrows(Exception.class,()->NativeValidation.validate(falseFull,PackageDelivery.schema(ROOT)));
        ObjectNode good=R4CoreTest.analyze(R4CoreTest.input("clean.js","export function clean(n){return n+1;}")).bundle();R4CoreTest.validate(good);assertEquals("FULL",good.path("analysis").path("achieved_mode").asText());
    }
    @Test void knownMarkupLanguagesRejectVueRelabeling()throws Exception {
        Map<String,String> expected=Map.of("EJS","HTML","PUG","PUG","DUST","DUST","VUE","VUE_TEMPLATE");Set<String> seen=new HashSet<>();
        for(JsonNode p:NativeFinalization.payloads(bundle))for(JsonNode r:p.path("regions"))if(Set.of("MARKUP","TEMPLATE").contains(r.path("region_role").asText())){String kind=r.path("container_kind").asText();assertEquals(expected.get(kind),r.path("language").asText());seen.add(kind);}
        assertEquals(expected.keySet(),seen);
        for(String kind:List.of("PUG","DUST","EJS")){ObjectNode bad=bundle.deepCopy();for(JsonNode p:NativeFinalization.payloads(bad))for(JsonNode r:p.path("regions"))if(r.path("container_kind").asText().equals(kind)&&r.path("region_role").asText().equals("MARKUP"))((ObjectNode)r).put("language","VUE_TEMPLATE");assertThrows(Exception.class,()->NativeValidation.validate(bad,PackageDelivery.schema(ROOT)));}
    }
    @Test void freshEquivalentInputsAndCompleteStageResume()throws Exception {
        Path checkpoint=run.resolve("equivalent-checkpoint");assertThrows(Exception.class,()->Main.main(new String[]{ROOT.toString(),second.toString(),checkpoint.toString(),"--checkpoint"}));
        ObjectNode other=(ObjectNode)Json.readStream(checkpoint.resolve("stage/semantic/bundle.json"),PackageDelivery.MEMBER_CAP);NativeValidation.validate(other,PackageDelivery.schema(ROOT));JsonNode otherInputs=Json.read(checkpoint.resolve("input-bindings.json"),16L<<20);
        ArrayNode comparisons=Json.arr();for(int i=0;i<5;i++){Json.Written comparison=Json.compareStream(published.resolve("package").resolve(PackageRoles.ROLES.get(i).path()),PackageRoles.projection(i,other,otherInputs),PackageDelivery.MEMBER_CAP);comparisons.add(Json.obj("role",PackageRoles.ROLES.get(i).name(),"sha256",comparison.sha256(),"byte_length",comparison.bytes(),"exact_equal",true));}
        Json.writeNew(run.resolve("determinism.json"),comparisons);
        new PackageDelivery(ROOT,checkpoint).resume(PackageInput.capture(ROOT,second.toString()),"Authorized controlled complete-stage resume");assertEquals("PUBLISHED_VERIFIED",PackageReader.validate(ROOT,checkpoint,true).path("status").asText());
        assertTrue(Files.list(checkpoint).anyMatch(p->p.getFileName().toString().startsWith("retry-")));
    }
    @Test void incompatibleInputProfileAndImplementationCannotResume()throws Exception {
        Path cp=run.resolve("incompatible-checkpoint");assertThrows(Exception.class,()->new PackageDelivery(ROOT,cp,"CHECKPOINT").produce(output,requestBinding));
        for(String field:List.of("policy","fresh_source_membership","host_binding","worker_binding")){ObjectNode changed=requestBinding.deepCopy();changed.set(field,Json.obj("changed",true));assertThrows(Exception.class,()->new PackageDelivery(ROOT,cp).resume(changed,"Explicit invalidation control"));}
        Files.writeString(cp.resolve("stage/semantic/bundle.json"),"{}",StandardOpenOption.TRUNCATE_EXISTING);assertThrows(Exception.class,()->new PackageDelivery(ROOT,cp).resume(requestBinding,"Truncated checkpoint must not be reused"));
    }
    static Path copy(String name)throws Exception {Path dir=Files.createDirectory(run.resolve(name));try(var paths=Files.walk(published.resolve("package"))){for(Path p:paths.toList()){Path to=dir.resolve("package").resolve(published.resolve("package").relativize(p));if(Files.isDirectory(p))Files.createDirectories(to);else Files.copy(p,to);}}Files.copy(published.resolve("publication-receipt.json"),dir.resolve("publication-receipt.json"));return dir;}
    static ObjectNode cli(String action,Path dir)throws Exception {
        Path log=run.resolve(dir.getFileName()+"-"+action+"-cli.log");
        String cp=ROOT.resolve("target/classes")+java.io.File.pathSeparator+Files.readString(ROOT.resolve("target/runtime-classpath.txt")).trim();
        List<String> command=List.of(Path.of(System.getProperty("java.home"),"bin","java.exe").toString(),"-Xmx512m","-cp",cp,"org.jsparser.PackageCli",action,ROOT.toString(),"unused-verification-input",dir.toString());
        Process process=new ProcessBuilder(command).directory(ROOT.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if(!process.waitFor(60,java.util.concurrent.TimeUnit.SECONDS)){process.destroyForcibly();fail("Tiny package CLI exceeded 60 seconds");}
        String output=Files.readString(log);JsonNode status=output.lines().filter(s->s.startsWith("{")).map(s->{try{return Json.MAPPER.readTree(s);}catch(Exception e){throw new RuntimeException(e);}}).filter(s->s.has("status")).findFirst().orElse(Json.obj());
        return Json.obj("action",action,"directory",dir.toString(),"exit_code",process.exitValue(),"result",status,"log",log.toString(),"command",String.join(" ",command));
    }
    @Test void priorityPublicationLocationAndCliExitMatrix()throws Exception {
        Path valid=copy("priority-valid"),missing=copy("priority-no-receipt"),stage=copy("priority-stage-with-receipt"),normal=copy("priority-stage-validation");
        Files.delete(missing.resolve("publication-receipt.json"));Files.move(stage.resolve("package"),stage.resolve("stage"));Files.move(normal.resolve("package"),normal.resolve("stage"));Files.delete(normal.resolve("publication-receipt.json"));
        ObjectNode good=cli("verify-package",valid),absent=cli("verify-package",missing),moved=cli("verify-package",stage),validation=cli("validate",normal);
        ArrayNode results=Json.arr(good,absent,moved,validation);Json.writeNew(run.resolve("priority-cli-matrix.json"),results);Files.write(ROOT.resolve("target/test-output/priority-fix/latest-f02.json"),Json.bytes(Json.obj("path",run.toString())));
        assertAll(
            ()->assertEquals(0,good.path("exit_code").asInt()),
            ()->assertEquals("PUBLISHED_VERIFIED",good.path("result").path("status").asText()),
            ()->assertEquals("PUBLICATION_UNCONFIRMED",PackageReader.validate(ROOT,missing,true).path("status").asText()),
            ()->assertNotEquals(0,absent.path("exit_code").asInt(),"Missing receipt must fail at CLI boundary"),
            ()->assertEquals("PUBLICATION_UNCONFIRMED",absent.path("result").path("status").asText()),
            ()->assertNotEquals(0,moved.path("exit_code").asInt(),"Stage bytes plus receipt are not published bytes"),
            ()->assertEquals("PUBLICATION_UNCONFIRMED",moved.path("result").path("status").asText()),
            ()->assertEquals(0,validation.path("exit_code").asInt()),
            ()->assertEquals("VALIDATED",validation.path("result").path("status").asText()),
            ()->assertFalse(Files.exists(stage.resolve("package"))),
            ()->assertFalse(Files.exists(missing.resolve("publication-receipt.json")))
        );
    }
    @Test void closedRoleDispatchAndChangedMissingDuplicateTargetsFail()throws Exception {
        for(String mutation:List.of("missing","duplicate","wrong-kind","unsafe","order","extra")) {
            Path dir=copy("role-"+mutation),path=dir.resolve("package/package-index.json");ObjectNode index=(ObjectNode)Json.read(path,1048576);ArrayNode a=(ArrayNode)index.path("artifacts");
            switch(mutation){case "missing"->a.remove(0);case "duplicate"->a.set(1,a.get(0));case "wrong-kind"->((ObjectNode)a.get(0)).put("role","ACTUAL_ADAPTER_OUTPUT");case "unsafe"->((ObjectNode)a.get(0)).put("path","../outside.json");case "order"->{JsonNode first=a.get(0);a.set(0,a.get(1));a.set(1,first);}case "extra"->index.put("success",true);}
            Files.write(path,Json.bytes(index));assertThrows(Exception.class,()->PackageReader.validate(ROOT,dir,false),mutation);
        }
    }
    @Test void publishedByteIndexReceiptAndExactProjectionCorruptionFail()throws Exception {
        Path changed=copy("changed-byte");Files.writeString(changed.resolve("package/semantic/bundle.json")," ",StandardOpenOption.APPEND);assertThrows(Exception.class,()->PackageReader.validate(ROOT,changed,true));
        Path missing=copy("missing-member");Files.delete(missing.resolve("package/evidence/path-scope.json"));assertThrows(Exception.class,()->PackageReader.validate(ROOT,missing,false));
        Path stale=copy("stale-receipt");ObjectNode receipt=(ObjectNode)Json.read(stale.resolve("publication-receipt.json"),1048576);receipt.put("package_index_sha256","0".repeat(64));Files.write(stale.resolve("publication-receipt.json"),Json.bytes(receipt));assertThrows(Exception.class,()->PackageReader.validate(ROOT,stale,true));
        Path role=copy("projection-corruption");Path file=role.resolve("package/evidence/path-scope.json");ObjectNode value=(ObjectNode)Json.read(file,PackageDelivery.MEMBER_CAP);((ObjectNode)value.path("files").get(0)).put("path","invented.js");Files.write(file,Json.bytes(value));ObjectNode index=(ObjectNode)Json.read(role.resolve("package/package-index.json"),1048576);for(JsonNode a:index.path("artifacts"))if(a.path("path").asText().equals("evidence/path-scope.json"))((ObjectNode)a).setAll(Json.obj("byte_length",Files.size(file),"sha256",Hashing.sha256HexOfFile(file)));Files.write(role.resolve("package/package-index.json"),Json.bytes(index));assertThrows(Exception.class,()->PackageReader.validate(ROOT,role,false));
    }
    @Test void interruptedMemberIndexAndReceiptNeverClaimPublication()throws Exception {
        for(String boundary:List.of("MEMBER_2","INDEX","RECEIPT")){Path dir=run.resolve("interrupt-"+boundary);assertThrows(Exception.class,()->new PackageDelivery(ROOT,dir,boundary).produce(output,requestBinding));assertFalse(Files.exists(dir.resolve("publication-receipt.json")));assertFalse(Files.exists(dir.resolve("package-result.json")));if(boundary.equals("RECEIPT"))assertEquals("PUBLICATION_UNCONFIRMED",PackageReader.validate(ROOT,dir,true).path("status").asText());else assertFalse(Files.exists(dir.resolve("package")));}
    }
    @Test void collisionUnavailableInvalidScalarIdentityAndCancelHaveNoSuccess()throws Exception {
        assertThrows(Exception.class,()->R4CoreTest.analyze(R4CoreTest.input("Same.js","const a=1"),R4CoreTest.input("same.js","const b=1")));
        ObjectNode unavailable=(ObjectNode)Json.read(request,1048576);unavailable.put("input_root",run.resolve("unavailable").toString());Path badRequest=run.resolve("unavailable.json");Json.writeNew(badRequest,unavailable);assertThrows(Exception.class,()->PackageInput.capture(ROOT,badRequest.toString()));
        ObjectNode dangling=bundle.deepCopy();((ObjectNode)dangling.path("entities").get(0)).put("owner_id","entity:"+"0".repeat(64));assertThrows(Exception.class,()->NativeValidation.validate(dangling,PackageDelivery.schema(ROOT)));
        WorkerSession worker=new WorkerSession(ROOT,TestSupport.node());worker.cancel();long before;try(var list=Files.list(ROOT.resolve("jobs"))){before=list.count();}assertThrows(InterruptedException.class,()->worker.run("ANALYZE_UNIT","SEMANTIC",List.of()));try(var list=Files.list(ROOT.resolve("jobs"))){assertEquals(before,list.count());}
    }
    @Test void actualFilesystemSafetyAndFiniteCaps()throws Exception {
        JsonNode qualified=Json.read(published.resolve("storage-qualification.json"),1048576);assertTrue(qualified.path("junction_rejected").asBoolean());assertTrue(qualified.path("existing_destination_preserved").asBoolean());assertTrue(qualified.path("case_collision_rejected").asBoolean());
        assertThrows(Exception.class,()->PackageDelivery.storage(ROOT,"publish",published.resolve("package"),published.resolve("package")));
        Path dir=copy("hardlink-alias");Files.createLink(dir.resolve("package/extra-link"),dir.resolve("package/semantic/bundle.json"));assertThrows(Exception.class,()->PackageReader.validate(ROOT,dir,false));
        PackageDelivery capped=new PackageDelivery(ROOT,run.resolve("cap-control"));capped.disk=PackageDelivery.PACKAGE_CAP-2;assertThrows(Exception.class,()->capped.reserve(3));assertThrows(Exception.class,()->capped.reserve(PackageDelivery.MEMBER_CAP+1));
        Path partial=run.resolve("interrupted-output.json");assertThrows(Exception.class,()->Json.writeNewBounded(partial,bundle,128));assertTrue(Files.size(partial)<=128);assertThrows(Exception.class,()->Json.readStream(partial,PackageDelivery.MEMBER_CAP));
    }
}
