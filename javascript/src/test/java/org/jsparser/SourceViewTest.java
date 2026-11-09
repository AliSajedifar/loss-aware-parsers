package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.jsparser.common.Hashing;
import org.jsparser.identity.Keys;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** One parser-owned collection; no benchmark answers or application execution. */
class SourceViewTest {
    static final Path ROOT=TestSupport.root();
    static Path run,fixture,request;static ProjectInventory inventory;static DevelopmentAnalysis.Output output;static ObjectNode bundle;
    static ObjectNode selector(String path,String mode)throws Exception{byte[] bytes=Files.readAllBytes(fixture.resolve(path));return Json.obj("path",path,"original_sha256",Hashing.sha256Hex(bytes),"original_byte_length",bytes.length,"mode",mode);}
    static JsonNode file(String name){for(JsonNode f:bundle.path("source_files"))if(f.path("path").asText().equals(name))return f;throw new AssertionError(name);}
    static JsonNode payload(String name){for(JsonNode x:bundle.path("extensions"))if(x.path("payload").path("source_file_id").equals(file(name).path("id")))return x.path("payload");throw new AssertionError(name);}
    static ObjectNode range(String raw,String needle){int a=raw.indexOf(needle);assertTrue(a>=0);return Json.obj("start",raw.substring(0,a).getBytes(StandardCharsets.UTF_8).length,"end",raw.substring(0,a+needle.length()).getBytes(StandardCharsets.UTF_8).length);}
    @BeforeAll static void prepare()throws Exception {
        run=Files.createTempDirectory(ROOT.resolve("output"),"source-view-control-");fixture=Files.createDirectory(run.resolve("input"));
        String app="// EXCLUDED_APP_SENTINEL\nconst Tool = require('./tool');\nconst partial = require('./db');\n// EXCLUDED_GAP_SENTINEL\nfunction createApp() {\n  const tool = new Tool();\n  const value = missingImport();\n// EXCLUDED_SUFFIX_SENTINEL\n  return 0;\n}\nmodule.exports = createApp;\n";
        String db="// EXCLUDED_DB_SENTINEL\nconst Database = require('external-db');\nconst db = new Database('permitted');\n// EXCLUDED_DB_GAP_SENTINEL\nmodule.exports = db;\n";
        Files.writeString(fixture.resolve("app.js"),app);Files.writeString(fixture.resolve("db.js"),db);
        Files.writeString(fixture.resolve("tool.js"),"class Tool { run() { return 1; } }\nmodule.exports = Tool;\n");
        Files.writeString(fixture.resolve("package.json"),"{\r\n  \"description\":\"EXCLUDED_METADATA_SENTINEL\",\r\n  \"type\" : \"commonjs\",\r\n  \"dependencies\" : {\"external-db\":\"1.0.0\"},\r\n  \"scripts\": {\"start\":\"EXCLUDED_SCRIPT_SENTINEL\"}\r\n}\r\n");
        ArrayNode views=Json.arr();views.add(selector("app.js","JS_RANGES").setAll(Json.obj("ranges",Json.arr(range(app,"const Tool = require('./tool');\nconst partial = require('./db');\n"),range(app,"function createApp() {\n  const tool = new Tool();\n"),range(app,"  const value = missingImport();\n")),"closure","FUNCTION_BODY_PREFIX_V1")));
        views.add(selector("db.js","JS_RANGES").setAll(Json.obj("ranges",Json.arr(range(db,"const Database = require('external-db');\nconst db = new Database('permitted');\n"),range(db,"module.exports = db;\n")))));
        views.add(selector("package.json","JSON_MEMBERS").setAll(Json.obj("members",Json.arr("type","dependencies"))));views.add(selector("tool.js","WHOLE"));
        ArrayNode originals=Json.arr();for(JsonNode v:views)originals.add(Json.obj("path",v.path("path"),"kind","FILE","raw_sha256",v.path("original_sha256")));
        ObjectNode req=Json.obj("route",SourceView.ROUTE,"repository_key","bounded-collection:source-view-control","revision","fixture-v1","input_root",fixture.toString(),"roots",Json.arr("."),"content_manifest_sha256",Keys.hash(originals),"source_views",views,"profiles",Json.arr(Json.obj("root",".","goal","COMMONJS","jsx",false,"realm","SERVER","purpose","PRODUCTION","extensions",Json.arr(".js",".cjs"),"directory_index",true)),"exclude",Json.arr());
        ArrayNode prepared=Json.arr();for(JsonNode v:views)prepared.add(SourceView.select(fixture,v).descriptor);req.set("prepared_views",prepared);req.put("input_root",run.toString());
        request=run.resolve("request.json");Json.writeNew(request,req);inventory=new ProjectInventory(request);
        output=new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze(inventory);bundle=output.bundle();
        Json.writeNew(run.resolve("native.json"),bundle);Json.writeNew(run.resolve("locations.json"),Json.obj("request",request.toString(),"worker_jobs",output.phases().stream().map(p->p.job().toString()).toList()));
    }
    @Test void exactCustodyCoordinatesAndInvalidSelections()throws Exception {
        for(SourceView v:inventory.sourceViews.values())assertEquals(v.descriptor,SourceView.restore(v.descriptor).descriptor);
        SourceView app=inventory.sourceViews.get("app.js");assertFalse(new String(app.admitted,StandardCharsets.UTF_8).contains("EXCLUDED_"));
        JsonNode first=app.descriptor.path("chunks").get(0);assertEquals(2,first.path("original_line").asInt());
        assertThrows(IllegalArgumentException.class,()->app.document("file").coordinates().utf16OffsetFromOriginal(1));
        ObjectNode bad=app.descriptor.deepCopy();bad.put("view_sha256","0".repeat(64));assertThrows(IllegalArgumentException.class,()->SourceView.restore(bad));
        ObjectNode selection=((ObjectNode)app.descriptor.path("selection")).deepCopy();((ObjectNode)selection.path("ranges").get(1)).put("start",0);ObjectNode overlapping=selection;assertThrows(IllegalArgumentException.class,()->SourceView.select(fixture,overlapping));
        selection=((ObjectNode)app.descriptor.path("selection")).deepCopy();selection.put("original_sha256","0".repeat(64));ObjectNode wrong=selection;assertThrows(IllegalArgumentException.class,()->SourceView.select(fixture,wrong));
        String unicode="// ignored\r\nconst café = '🙂';\r\n// ignored suffix";Files.writeString(run.resolve("unicode.js"),unicode);
        byte[] raw=unicode.getBytes(StandardCharsets.UTF_8);ObjectNode r=range(unicode,"const café = '🙂';\r\n");
        ObjectNode us=Json.obj("path","unicode.js","mode","JS_RANGES","original_sha256",Hashing.sha256Hex(raw),"original_byte_length",raw.length,"ranges",Json.arr(r));SourceView v=SourceView.select(run,us);
        var doc=v.document("file");var span=doc.coordinates().spanFromUtf16("file",0,doc.text().length());assertEquals(2,span.startPosition().line());assertEquals(3,span.endPosition().line());assertEquals(r.path("end").asInt(),span.endOriginalByte());
        ((ObjectNode)us.path("ranges").get(0)).put("end",unicode.substring(0,unicode.indexOf("🙂")).getBytes(StandardCharsets.UTF_8).length+1);assertThrows(IllegalArgumentException.class,()->SourceView.select(run,us));
    }
    @Test void independentOwnersTargetsAndHonestUnknowns(){
        JsonNode fn=null,tool=null;for(JsonNode e:bundle.path("entities")){if(e.path("name").asText().equals("createApp")&&e.path("kind").asText().equals("EXECUTABLE"))fn=e;if(e.path("name").asText().equals("Tool")&&e.path("kind").asText().equals("CLASS"))tool=e;}
        assertNotNull(fn);assertNotNull(tool);assertEquals("SYNTHETICALLY_CLOSED_PREFIX",fn.path("source_extent").asText());assertFalse(fn.path("exact_source_slice").asText().endsWith("}"));
        boolean found=false,unknown=false;for(JsonNode call:bundle.path("invocation_sites"))if(call.path("file_id").equals(file("app.js").path("id"))){
            if(call.path("lexical_descriptor").asText().equals("Tool")){assertEquals(fn.path("id"),call.path("caller_id"));assertEquals(tool.path("id"),call.path("declared_target").path("target").path("stable_id"));found=true;}
            if(call.path("lexical_descriptor").asText().equals("missingImport")){assertEquals("UNRESOLVED",call.path("declared_target").path("status").asText());unknown=true;}
        }assertTrue(found);assertTrue(unknown);
        boolean partial=false;for(JsonNode m:payload("app.js").path("module_occurrences"))for(JsonNode b:m.path("bindings"))if(m.path("specifier_value").path("text").asText().equals("./db")){
            assertEquals("RECOVERED_PARTIAL",b.path("target").path("status").asText());assertEquals("PARTIAL",b.path("target").path("candidate_completeness").asText());assertFalse(b.path("target").path("candidates").isEmpty());partial=true;
        }assertTrue(partial);
        assertFalse(Json.canonical(payload("app.js").path("module_occurrences")).contains("module.exports"));
        for(JsonNode m:payload("app.js").path("source_maps"))assertEquals("NEVER_PUBLISH_AS_AUTHORED",m.path("synthetic_fact_policy").asText());
    }
    @Test void leakageAndMutationRejection()throws Exception {
        assertNoLeak(bundle);
        for(JsonNode extension:bundle.path("extensions"))assertEquals("Native development analysis; "+WorkerSession.VIEW_PROTOCOL,extension.path("provenance").asText());
        for(var phase:output.phases())try(var paths=Files.walk(phase.job())){for(Path p:paths.filter(Files::isRegularFile).toList()){String text=Files.readString(p,StandardCharsets.UTF_8);assertFalse(text.contains("EXCLUDED_"),p.toString());}}
        ObjectNode mutated=bundle.deepCopy();for(JsonNode f:mutated.path("source_files"))if(f.has("source_view")){((ObjectNode)f.path("source_view")).put("leaked","EXCLUDED_EXTRA");break;}
        assertThrows(IllegalArgumentException.class,()->NativeValidation.validate(mutated,SourceView.schema(ROOT,true)));
        ObjectNode bad=bundle.deepCopy();for(JsonNode e:bad.path("entities"))if(e.has("source_segments")){((ObjectNode)e.path("source_segments").get(0)).put("start_original_byte",0);break;}
        assertThrows(IllegalArgumentException.class,()->NativeValidation.validate(bad,SourceView.schema(ROOT,true)));
    }
    static void assertNoLeak(JsonNode n){if(n.isTextual()){assertFalse(n.asText().contains("EXCLUDED_"));try{assertFalse(new String(Base64.getDecoder().decode(n.asText()),StandardCharsets.UTF_8).contains("EXCLUDED_"));}catch(IllegalArgumentException ignored){}}else if(n.isContainerNode())for(JsonNode child:n)assertNoLeak(child);}
    @Test void legacyWholeSourceAndCatalog()throws Exception {
        byte[] raw=Files.readAllBytes(fixture.resolve("tool.js"));var legacy=new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze("bounded-collection:legacy-control","fixture-v1",List.of(new DevelopmentAnalysis.Input("tool.js",raw,"COMMONJS",false,"."))).bundle();
        assertEquals(DevelopmentAnalysis.SCHEMA,legacy.path("analysis").path("schema_version").asText());assertEquals(Base64.getEncoder().encodeToString(raw),legacy.path("source_files").get(0).path("original_content_base64").asText());
        Set<String> oldNames=new TreeSet<>(),newNames=new TreeSet<>();for(JsonNode e:legacy.path("entities"))if(e.has("name"))oldNames.add(e.path("kind").asText()+":"+e.path("name").asText());for(JsonNode e:bundle.path("entities"))if(e.path("file_id").equals(file("tool.js").path("id"))&&e.has("name"))newNames.add(e.path("kind").asText()+":"+e.path("name").asText());assertEquals(oldNames,newNames);
        NativeValidation.validateCatalogScope(bundle);assertEquals(DevelopmentAnalysis.catalogSubjects(bundle.path("build_units")),bundle.path("extensions").findValues("subjects").stream().filter(x->x.equals(DevelopmentAnalysis.catalogSubjects(bundle.path("build_units")))).findFirst().orElseThrow());
    }
    @Test void checkpointPublicationAndSelectionBinding()throws Exception {
        Path destination=run.resolve("publication");JsonNode binding=PackageInput.capture(ROOT,request.toString());
        assertThrows(PackageDelivery.CheckpointReady.class,()->new PackageDelivery(ROOT,destination,"CHECKPOINT").produce(output,binding));
        ObjectNode changed=binding.deepCopy();((ObjectNode)changed.path("policy")).put("revision","different");assertThrows(Exception.class,()->PackageDelivery.verifyCheckpoint(ROOT,destination,changed));
        new PackageDelivery(ROOT,destination).resume(binding,"Focused source-view checkpoint publication control");
        JsonNode index=Json.read(destination.resolve("package/package-index.json"),1<<20);assertEquals(SourceView.SCHEMA,index.path("bundle_schema_version").asText());assertEquals(8,index.path("artifacts").size());assertTrue(Files.isRegularFile(destination.resolve("publication-receipt.json")));
        try(var files=Files.walk(destination)){for(Path p:files.filter(Files::isRegularFile).filter(p->p.toString().endsWith(".json")).toList())assertNoLeak(Json.read(p,32L<<20));}
    }
}
