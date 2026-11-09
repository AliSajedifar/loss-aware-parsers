package org.jsparser;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import org.jsparser.common.Hashing;
import org.jsparser.identity.Keys;

class R14CapacityTest {
    private static final Path ROOT=TestSupport.root();
    @Test void legacyEjsIncludeRemainsAVisibleHostRegionWithoutInventedJavascript() throws Exception {
        String source="<%- include ./partials/head %><%= title %><%- include('./modern') %><% include / denominator / divisor %><script>window.show('ok')</script>";
        var inputs=List.of(new DevelopmentAnalysis.Input("legacy.ejs",source.getBytes(StandardCharsets.UTF_8),"SCRIPT",false,"."),new DevelopmentAnalysis.Input("invalid.ejs","<%- include ./head + unsafe %>".getBytes(StandardCharsets.UTF_8),"SCRIPT",false,"."));
        var output=new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze("r14-legacy-ejs","source-control",inputs);ObjectNode bundle=output.bundle();JsonNode payload=R9ProjectTest.payload(bundle,"legacy.ejs");
        assertEquals("PARSED_FULL",R9ProjectTest.file(bundle,"legacy.ejs").path("parse_status").asText());assertEquals("PARSED_FAILED",R9ProjectTest.file(bundle,"invalid.ejs").path("parse_status").asText());
        assertEquals("PARTIAL",payload.path("container_coverage").asText());boolean retained=false;
        for(JsonNode region:payload.path("regions")) {
            JsonNode span=region.path("content_span");String raw=source.substring(span.path("start_original_byte").asInt(),span.path("end_original_byte").asInt());
            if(raw.trim().equals("include ./partials/head")){assertEquals("DEFERRED",region.path("admission").asText());assertEquals("OTHER",region.path("language").asText());retained=true;}
        }
        assertTrue(retained);assertTrue(Json.canonical(bundle).contains("EJS_LEGACY_LITERAL_INCLUDE_HOST_UNINTERPRETED"));
        long includes=R12SourceSurfacesTest.calls(bundle,"legacy.ejs").stream().filter(c->c.path("lexical_descriptor").asText().equals("include")).count();assertEquals(1,includes);
        assertTrue(payload.path("references").findValuesAsText("requested_name").containsAll(List.of("title","denominator","divisor")));
        for(JsonNode map:payload.path("source_maps"))assertFalse(map.path("virtual_text").asText().contains("include ./partials/head"));
        NativeValidation.validate(bundle,R4CoreTest.schema());
    }
    @Test void astScopeOwnershipSurvivesDiscriminantsAndComputedMethodKeys() throws Exception {
        String source="function f(x){ switch (choose('argument', [7])) { case 'case': return 42; } switch (({x}={x:8})) { default: return x; } } class C { ['computed'](){ return 'body'; } }";
        var output=new DevelopmentAnalysis(ROOT,TestSupport.node()).withoutTransientTrace().analyze("r14-source-owner","source-control",List.of(new DevelopmentAnalysis.Input("scope.js",source.getBytes(StandardCharsets.UTF_8),"MODULE",false,".")));
        ObjectNode bundle=output.bundle();JsonNode payload=R9ProjectTest.payload(bundle,"scope.js");String body=null,switchScope=null;
        for(JsonNode entity:bundle.path("entities"))if(entity.path("kind").asText().equals("SCOPE")) {
            if(entity.path("span").path("start_original_byte").asInt()==source.indexOf('{'))body=entity.path("id").asText();
            if(entity.path("span").path("start_original_byte").asInt()==source.indexOf("switch"))switchScope=entity.path("id").asText();
        }
        assertNotNull(body);assertNotNull(switchScope);assertNotEquals(body,switchScope);
        for(String slice:List.of("'argument'","7","'case'","42")) {
            JsonNode literal=ComposedTest.find(payload.path("literals"),"exact_source_slice",slice);JsonNode candidate=null;
            for(JsonNode c:payload.path("native_candidate_universe"))for(JsonNode id:c.path("output_fact_ids"))if(id.equals(literal.path("id")))candidate=c;
            assertNotNull(candidate,slice);assertEquals(Set.of("'argument'","7").contains(slice)?body:switchScope,candidate.path("owner_id").asText());
        }
        assertFalse(Json.canonical(bundle).contains("source_scope_ref"));NativeValidation.validate(bundle,R4CoreTest.schema());
        String fileId=bundle.path("source_files").get(0).path("id").asText();
        var input=new WorkerSession.Input("wrong-owner-control",fileId,"context:"+Hashing.sha256Hex("owner-context"),"region:"+Hashing.sha256Hex("owner-region"),"parse-unit:"+Hashing.sha256Hex("owner-unit"),source,"MODULE",false);
        var handoff=new WorkerSession(ROOT,TestSupport.node()).run("ANALYZE_UNIT","SEMANTIC",List.of(input));
        List<JsonNode> changed=new ArrayList<>();boolean mutated=false;
        for(JsonNode line:handoff.lines()) {ObjectNode copy=line.deepCopy();JsonNode record=copy.path("record");if(record.path("record_kind").asText().equals("LITERAL")&&record.path("value").path("exact_source_slice").asText().equals("'argument'")){((ObjectNode)record.path("value")).set("source_scope_ref",Json.obj("local_ref","program"));mutated=true;}changed.add(copy);}
        assertTrue(mutated);var exactDocument=org.jsparser.source.SourceDocument.decode(fileId,source.getBytes(StandardCharsets.UTF_8),"UTF-8");
        var decoder=new ProjectionDecoder(exactDocument,input.contextId(),input.regionId(),input.parseUnitId(),0,source.length(),new Keys(),R4CoreTest.schema().path("$defs"),Set.of(fileId,input.contextId(),input.regionId(),input.parseUnitId()),changed);decoder.decode();
        Map<String,String> dimensions=new HashMap<>();for(String family:ProjectionDecoder.FAMILY.values())dimensions.put(family,"dimension:"+Hashing.sha256Hex(family));for(String family:List.of("JS.ENTITY","JS.BINDING"))dimensions.put(family,"dimension:"+Hashing.sha256Hex(family));
        assertTrue(assertThrows(IllegalArgumentException.class,()->CandidateClosure.close(decoder,new Keys(),dimensions)).getMessage().contains("INDEPENDENT_OCCURRENCE_MISSING_OR_WRONG_OWNER"));
        var document=org.jsparser.source.SourceDocument.decode("file:"+Hashing.sha256Hex("control"),new byte[]{120},"UTF-8");
        for(String target:List.of("missing","object")) {
            List<JsonNode> lines=List.of(Json.obj("channel","FACT_BATCH","record",Json.obj("handle","object","record_kind","ENTITY","value",Json.obj("kind","OBJECT"))),Json.obj("channel","FACT_BATCH","record",Json.obj("handle","literal","record_kind","LITERAL","value",Json.obj("source_scope_ref",Json.obj("local_ref",target)))));
            assertThrows(IllegalArgumentException.class,()->new ProjectionDecoder(document,"context","region","unit",0,1,new Keys(),R4CoreTest.schema().path("$defs"),Set.of(),lines));
        }
    }
    @Test void exactFileSyntaxSelectionPreservesOtherFilesAndRequiredMemberships() throws Exception {
        Path input=Files.createTempDirectory(ROOT.resolve("output"),"r14-syntax-input-");
        byte[] a="export const view=<section/>;".getBytes(StandardCharsets.UTF_8),b="module.exports=function(value){return value;};".getBytes(StandardCharsets.UTF_8);Files.write(input.resolve("view.js"),a);Files.write(input.resolve("server.js"),b);
        ArrayNode rows=Json.arr(Json.obj("path","server.js","kind","FILE","raw_sha256",Hashing.sha256Hex(b)),Json.obj("path","view.js","kind","FILE","raw_sha256",Hashing.sha256Hex(a)));
        ObjectNode directory=Json.obj("root",".","goal","COMMONJS","jsx",false,"realm","SERVER","purpose","PRODUCTION"),exact=directory.deepCopy();exact.put("root","view.js");exact.put("goal","MODULE");exact.put("jsx",true);ObjectNode test=exact.deepCopy();test.put("purpose","TEST");
        Path request=input.resolveSibling(input.getFileName()+".json");Json.writeNew(request,Json.obj("route","PROJECT_ROOTS_R9","repository_key","bounded-collection:r14-syntax-control","revision","unchanged-source","input_root",input.toString(),"roots",Json.arr("."),"content_manifest_sha256",Keys.hash(rows),"profiles",Json.arr(directory,exact),"memberships",Json.arr(Json.obj("pattern","view.js","profile",test)),"exclude",Json.arr()));
        ProjectInventory inventory=new ProjectInventory(request);assertEquals("COMMONJS",inventory.goal("server.js"));assertEquals("MODULE",inventory.goal("view.js"));assertEquals(2,inventory.profilesFor("view.js").size());assertEquals(rows,inventory.inventory);
        var output=new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze(inventory);ObjectNode bundle=output.bundle();
        assertEquals(2,bundle.path("source_files").size());assertEquals(2,R9ProjectTest.payload(bundle,"view.js").path("parse_units").size());assertEquals(1,R9ProjectTest.payload(bundle,"server.js").path("parse_units").size());
        for(JsonNode file:bundle.path("source_files"))assertEquals("PARSED_FULL",file.path("parse_status").asText());
        ProjectValidation.validate(bundle,inventory);NativeValidation.validate(bundle,R4CoreTest.schema());
    }
    @Test void stableCommonjsObjectBindingRetainsMemberOriginWithoutInventingMutableTargets() throws Exception {
        Map<String,String> sources=new LinkedHashMap<>();String object="{transform: function(value){ return value; }}";
        sources.put("stable.cjs","var api="+object+"; module.exports=api;");
        sources.put("written.cjs","var api="+object+"; api.transform=unknown; module.exports=api;");
        sources.put("reassigned.cjs","var api="+object+"; api=unknown; module.exports=api;");
        sources.put("escaped.cjs","var api="+object+"; escape(api); module.exports=api;");
        sources.put("conditional.cjs","if(flag) var api="+object+"; module.exports=api;");
        sources.put("later.cjs","module.exports=api; var api="+object+";");
        sources.put("shadowed.cjs","var module={}; var api="+object+"; module.exports=api;");
        StringBuilder consumer=new StringBuilder();for(String path:List.copyOf(sources.keySet())){String name=path.substring(0,path.indexOf('.'));consumer.append("var ").append(name).append("=require('./").append(path).append("'); (()=>").append(name).append(".transform(1))();");}
        sources.put("consume.cjs",consumer.toString());sources.put("esm.mjs","var api="+object+"; module.exports=api; api.transform(1);");
        List<DevelopmentAnalysis.Input> inputs=new ArrayList<>();for(var e:sources.entrySet())inputs.add(new DevelopmentAnalysis.Input(e.getKey(),e.getValue().getBytes(StandardCharsets.UTF_8),e.getKey().endsWith("mjs")?"MODULE":"COMMONJS",false,"."));
        var result=new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze("r14-commonjs-object","frozen-control",inputs);var b=result.bundle();
        JsonNode property=null;for(JsonNode p:R9ProjectTest.payload(b,"stable.cjs").path("property_occurrences"))if(p.path("key").path("static_value").path("text").asText().equals("transform"))property=p;
        assertNotNull(property);JsonNode target=ComposedTest.find(b.path("entities"),"id",property.path("value_entity_id").asText());
        assertEquals("EXECUTABLE",target.path("kind").asText());R10CorrectionsTest.local(R10CorrectionsTest.call(b,"consume.cjs","stable.transform").path("declared_target"),target);
        JsonNode imported=R11ModuleSurfacesTest.question(b,"consume.cjs","./stable.cjs","default");assertEquals("BINDING",ComposedTest.find(b.path("entities"),"id",imported.path("target").path("stable_id").asText()).path("kind").asText());
        for(String name:List.of("written","reassigned","escaped","conditional","later","shadowed"))R10CorrectionsTest.unestablished(R10CorrectionsTest.call(b,"consume.cjs",name+".transform").path("declared_target"));
        R10CorrectionsTest.unestablished(R10CorrectionsTest.call(b,"esm.mjs","api.transform").path("declared_target"));
        for(JsonNode call:b.path("invocation_sites"))assertEquals("UNKNOWN",call.path("runtime_dispatch").path("status").asText());
        NativeValidation.validate(b,R4CoreTest.schema());
    }
    @Test void spilledContainersPreserveAliasingOrderingNumbersAndRejectCorruption() throws Exception {
        var original=Json.arr();for(int i=0;i<160;i++)original.add(Json.obj("index",i,"text","é😀"+i,"list",Json.arr(i,i+1)));
        try(var store=new GraphSpill(ROOT,1,32L<<20)) {
            ArrayNode spilled=(ArrayNode)store.new Copier().copy(original);byte[] bytes=Json.bytes(original);store.flushAndEvict();assertArrayEquals(bytes,Json.bytes(spilled));
            ObjectNode held=(ObjectNode)spilled.get(10);ArrayNode heldList=(ArrayNode)held.path("list");store.flushAndEvict();held.put("new",42);heldList.add(99);assertSame(held,spilled.get(10));assertSame(heldList,spilled.get(10).path("list"));
            ((ObjectNode)original.get(10)).put("new",42);((ArrayNode)original.get(10).path("list")).add(99);assertArrayEquals(Json.bytes(original),Json.bytes(spilled));
            Iterator<Map.Entry<String,JsonNode>> fields=held.fields();var entry=fields.next();entry.setValue(Json.node(123));((ObjectNode)original.get(10)).set(entry.getKey(),Json.node(123));fields.next();fields.remove();((ObjectNode)original.get(10)).remove("text");
            JsonNode external=Json.obj("late",1);held.set("alias",external);store.flushAndEvict();((ObjectNode)external).put("late",2);assertEquals(2,spilled.get(10).path("alias").path("late").asInt());((ObjectNode)original.get(10)).set("alias",external);
            store.flushAndEvict();assertArrayEquals(Json.bytes(original),Json.bytes(spilled));
            int id=((GraphSpill.Stored)spilled).storeId();store.flushAndEvict();long offset=store.pages.get(id/GraphSpill.WIDTH).offset;
            try(var file=new java.io.RandomAccessFile(store.file.toFile(),"rw")){file.seek(offset);file.write(0);}
            assertThrows(java.io.UncheckedIOException.class,spilled::size);
        }
    }
    @Test void diskStagedWholeAnalysisMatchesOrdinaryGraphBytes() throws Exception {
        var inputs=List.of(new DevelopmentAnalysis.Input("lib.js","export function f(x){return ()=>x++;}".getBytes(StandardCharsets.UTF_8),"MODULE",false,"."),new DevelopmentAnalysis.Input("main.js","import {f} from './lib.js'; class C { constructor(x){this.f=()=>x;} } f(1);".getBytes(StandardCharsets.UTF_8),"MODULE",false,"."));
        Path node=TestSupport.node();var ordinary=new DevelopmentAnalysis(ROOT,node).withoutTransientTrace().analyze("spill-control","same-source",inputs);
        DevelopmentAnalysis analyzer=null;
        try {
            System.setProperty("jsparser.resources.graph_location","3");assertThrows(IllegalArgumentException.class,()->new GraphSpill(ROOT,2,64L<<20));
            System.setProperty("jsparser.resources.graph_location","2");
            System.setProperty("jsparser.resources.graph_cache_pages","2");analyzer=new DevelopmentAnalysis(ROOT,node).withoutTransientTrace();var staged=analyzer.analyze("spill-control","same-source",inputs);
            boolean located=false;for(JsonNode metric:staged.measurements())if(metric.path("phase").asText().equals("private_graph_spill")){assertEquals(Path.of(System.getProperty("java.io.tmpdir")).resolve("jsparser-r14-capacity").toAbsolutePath().normalize(),Path.of(metric.path("path").asText()).toAbsolutePath().normalize().getParent());located=true;}assertTrue(located);
            assertArrayEquals(Json.bytes(ordinary.bundle()),Json.bytes(staged.bundle()));assertEquals(ordinary.inputBindings(),staged.inputBindings());
            NativeValidation.validate(staged.bundle(),Json.read(ROOT.resolve("src/main/resources/contracts/rc1/javascript-bundle-0.1.0-rc1.schema.json"),1048576));
            Path parent=Files.createTempDirectory(ROOT.resolve("output"),"r14-spill-package-"),attempt=parent.resolve("published");
            Path inputRoot=Files.createDirectory(parent.resolve("inputs"));ArrayNode members=Json.arr();
            for(var input:inputs){Files.write(inputRoot.resolve(input.path()),input.bytes());members.add(Json.obj("path",input.path(),"source_path",input.path(),"sha256",org.jsparser.common.Hashing.sha256Hex(input.bytes()),"goal",input.goal(),"jsx",input.jsx(),"base",input.base()));}
            Path request=parent.resolve("request.json");Json.writeNew(request,Json.obj("repository_key","spill-control","revision","same-source","input_root",inputRoot.toString(),"files",members));
            ObjectNode actualBinding=PackageInput.capture(ROOT,request.toString());
            ObjectNode wrongHost=actualBinding.deepCopy();wrongHost.put("host_binding","wrong");
            assertThrows(Exception.class,()->new PackageDelivery(ROOT,parent.resolve("wrong-host")).produce(staged,wrongHost));
            new PackageDelivery(ROOT,attempt).produce(staged,actualBinding);
            try(var reader=new GraphSpill(ROOT,2,64L<<20);var scope=reader.activate()) {
                assertEquals("PUBLISHED_VERIFIED",PackageReader.validate(ROOT,attempt,true).path("status").asText());
            }
        } finally {System.clearProperty("jsparser.resources.graph_cache_pages");System.clearProperty("jsparser.resources.graph_location");if(analyzer!=null)analyzer.closeGraph();}
    }
    @Test void compactCoordinateIndexPreservesEveryScalarAndBomBoundary() {
        for(String source:List.of("","ascii\r\nline\u2028", "é中😀z", "😀😀\n"))for(boolean bom:List.of(false,true)) {
            byte[] text=source.getBytes(StandardCharsets.UTF_8),raw=new byte[text.length+(bom?3:0)];
            if(bom){raw[0]=(byte)239;raw[1]=(byte)187;raw[2]=(byte)191;}System.arraycopy(text,0,raw,bom?3:0,text.length);
            var coordinates=org.jsparser.source.SourceDocument.decode("control",raw,"UTF-8").coordinates();Set<Integer> valid=new HashSet<>();
            for(int u=0;u<=source.length();) {int bytes=source.substring(0,u).getBytes(StandardCharsets.UTF_8).length;valid.add(bytes);assertEquals(u,coordinates.utf16OffsetFromUtf8(bytes));assertEquals(u,coordinates.utf16OffsetFromOriginal(bytes+(bom?3:0)));assertEquals(bytes,coordinates.utf8OffsetFromUtf16(u));if(u==source.length())break;u+=Character.charCount(source.codePointAt(u));}
            for(int b=-1;b<=text.length+1;b++)if(!valid.contains(b)){int offset=b;assertThrows(IllegalArgumentException.class,()->coordinates.utf16OffsetFromUtf8(offset));}
            if(bom)for(int b=0;b<3;b++){int offset=b;assertThrows(IllegalArgumentException.class,()->coordinates.utf16OffsetFromOriginal(offset));}
            for(int u=0;u<source.length();u++)if(Character.isLowSurrogate(source.charAt(u))){int offset=u;assertThrows(IllegalArgumentException.class,()->coordinates.utf8OffsetFromUtf16(offset));}
        }
    }
    @Test void progressRequiresNewHashVerifiedCompletedPrefix() throws Exception {
        Path job=Files.createTempDirectory(ROOT.resolve("jobs"),"r14-progress-");byte[] bytes="{}\n".getBytes(StandardCharsets.UTF_8);Files.write(job.resolve("result.jsonl"),bytes);
        var p=new WorkerSession.VerifiedProgress(job,2);var marker=Json.obj("completed_units",1,"result_byte_length",bytes.length,"result_sha256",Hashing.sha256Hex(bytes));
        Files.writeString(job.resolve("progress.jsonl"),Json.canonical(marker)+"\n");assertTrue(p.advance());assertFalse(p.advance());
        Files.writeString(job.resolve("progress.jsonl"),Json.canonical(marker)+"\n",StandardOpenOption.APPEND);assertFalse(p.advance());
        Files.writeString(job.resolve("result.jsonl"),"[]\n",StandardOpenOption.APPEND);marker.put("completed_units",2);marker.put("result_byte_length",6);
        Files.writeString(job.resolve("progress.jsonl"),Json.canonical(marker)+"\n",StandardOpenOption.APPEND);assertThrows(java.io.IOException.class,p::advance);
    }
    @Test void batchingAndRawReleasePreserveWholeGraphCanonicalBytes() throws Exception {
        var inputs=List.of(new DevelopmentAnalysis.Input("lib.js","export function f(x){ return ()=>x++; }".getBytes(StandardCharsets.UTF_8),"MODULE",false,"."),new DevelopmentAnalysis.Input("main.js","import {f} from './lib.js'; class C { constructor(x){ this.f=()=>x; } } f(1);".getBytes(StandardCharsets.UTF_8),"MODULE",false,"."));
        Path node=TestSupport.node();
        var retained=new DevelopmentAnalysis(ROOT,node).analyze("capacity-control","same-source",inputs);
        try {
            System.setProperty("jsparser.resources.worker_batch_units","1");
            var released=new DevelopmentAnalysis(ROOT,node).withoutTransientTrace().analyze("capacity-control","same-source",inputs);
            assertArrayEquals(Json.bytes(retained.bundle()),Json.bytes(released.bundle()));
            assertEquals(retained.inputBindings(),released.inputBindings());assertTrue(released.projections().isEmpty());
        } finally {System.clearProperty("jsparser.resources.worker_batch_units");}
    }
    @Test void directDomainCheckMatchesCanonicalWriterAndStrictIntake() throws Exception {
        var accepted=List.of(Json.obj("unicode", "é😀\n\u0000", "integer",9007199254740991L,"min",-9007199254740991L),Json.arr(true,false,0,Json.obj(),Json.arr()));
        for(var n:accepted){byte[] before=Json.bytes(n);Json.WRITER.validateDomain(n);assertArrayEquals(before,Json.bytes(Json.parse(before)));}
        var rejected=List.of(Json.MAPPER.readTree("null"),Json.MAPPER.readTree("1.1"),Json.MAPPER.readTree("9007199254740992"),Json.MAPPER.readTree("9223372036854775808"),Json.obj("bad","\uD800"),Json.obj("\uDC00",true));
        for(var n:rejected){assertThrows(IllegalArgumentException.class,()->Json.WRITER.validateDomain(n));assertThrows(IllegalArgumentException.class,()->Json.bytes(n));}
        for(String invalid:List.of("{\"x\":1,\"x\":2}","{}{}","{\"x\":\"\\ud800\"}","[null]"))assertThrows(Exception.class,()->Json.parse(invalid.getBytes(StandardCharsets.UTF_8)));
        assertThrows(Exception.class,()->Json.parse(new byte[]{(byte)0xef,(byte)0xbb,(byte)0xbf,'{','}'}));
        assertThrows(Exception.class,()->Json.parse(new byte[]{'"',(byte)0xc0,(byte)0xaf,'"'}));
    }
    @Test void fullCollectionBeyondOldDefaultRetainsBytesAndRejectsActualBoundary() throws Exception {
        Path dir=Files.createTempDirectory(ROOT.resolve("output"),"r14-capacity-input-");var inventory=Json.arr();
        byte[] raw=new byte[450000];Arrays.fill(raw,(byte)' ');
        for(int i=0;i<10;i++){String name="f"+i+".js";Files.write(dir.resolve(name),raw);inventory.add(Json.obj("path",name,"kind","FILE","raw_sha256",Hashing.sha256Hex(raw)));}
        Path request=dir.resolveSibling(dir.getFileName()+".json");Json.writeNew(request,Json.obj("route","PROJECT_ROOTS_R9","repository_key","bounded-collection:capacity-control","revision","immutable-control","input_root",dir.toString(),"roots",Json.arr("."),"content_manifest_sha256",Keys.hash(inventory),"profiles",Json.arr(),"exclude",Json.arr()));
        assertThrows(IllegalArgumentException.class,()->new ProjectInventory(request));
        String key="jsparser.resources.input_collection_bytes";
        try {
            System.setProperty(key,"4500000");var loaded=new ProjectInventory(request);assertEquals(10,loaded.bytes.size());assertEquals(4500000,loaded.bytes.values().stream().mapToInt(b->b.length).sum());assertEquals(inventory,loaded.inventory);
            System.setProperty(key,"4499999");assertThrows(IllegalArgumentException.class,()->new ProjectInventory(request));
            System.setProperty(key,"0");assertThrows(IllegalArgumentException.class,ResourceLimits::inputCollection);
            System.setProperty(key,"9007199254740992");assertThrows(IllegalArgumentException.class,ResourceLimits::inputCollection);
        } finally {System.clearProperty(key);}
    }
    @Test void largerManifestReachesOwnedWorkerAndVerifiedReader() throws Exception {
        String key="jsparser.resources.manifest_bytes",file="file:"+Hashing.sha256Hex("capacity");
        List<WorkerSession.Input> inputs=new ArrayList<>();
        for(int i=0;i<220;i++)inputs.add(new WorkerSession.Input("k"+i+"x".repeat(4000),file,"context:"+Hashing.sha256Hex("c"),"region:"+Hashing.sha256Hex("r"),"parse-unit:"+Hashing.sha256Hex("u"),"let x=1;","MODULE",false));
        try {
            System.setProperty(key,"3145728");var result=new WorkerSession(ROOT,TestSupport.node()).run("ANALYZE_UNIT","SYNTAX_SMOKE",inputs);
            assertTrue(Files.size(result.job().resolve("request.json"))>1048576);assertEquals(3145728,result.request().path("limits").path("manifest_bytes").asInt());assertEquals(220,result.completion().path("units").size());assertFalse(result.lines().isEmpty());
            System.setProperty(key,"1048576");assertThrows(IllegalArgumentException.class,()->WorkerSession.validateRequest(result.request()));
        } finally {System.clearProperty(key);}
    }
}
