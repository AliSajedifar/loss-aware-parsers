package org.jsparser;

import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;

/** Source-defined boundary assertions; inputs and eval strings are never executed. */
class R8ContextTest {
    static final Path ROOT=TestSupport.root();
    static final String CLASS="class-initializer-roots.js",PRIVATE="private-contexts.js",DYNAMIC="dynamic-joins.cjs";
    static ObjectNode bundle;
    static final Map<String,String> source=new LinkedHashMap<>();
    @BeforeAll static void compose()throws Exception {
        List<DevelopmentAnalysis.Input> inputs=new ArrayList<>();
        for(String name:List.of(CLASS,PRIVATE,DYNAMIC,"dep.cjs","private-spelling.js")) {
            byte[] bytes=Files.readAllBytes(ROOT.resolve("src/test/resources/r8/"+name));source.put(name,new String(bytes,java.nio.charset.StandardCharsets.UTF_8));
            inputs.add(new DevelopmentAnalysis.Input(name,bytes,name.endsWith(".cjs")?"COMMONJS":"MODULE",false,"."));
        }
        var out=new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze("r8:context-controls","source-defined",inputs);
        bundle=out.bundle();R4CoreTest.validate(bundle);
        Path dir=ROOT.resolve("target/test-output/r8/development");Files.createDirectories(dir);Files.write(dir.resolve("bundle.json"),Json.bytes(bundle));
        Files.write(dir.resolve("input-bindings.json"),Json.bytes(out.inputBindings()));
        for(JsonNode f:bundle.path("source_files"))assertEquals("PARSED_FULL",f.path("parse_status").asText());
    }
    static JsonNode p(JsonNode b,String file){return R4CoreTest.payload(b,file);}
    static JsonNode byId(JsonNode rows,JsonNode id,String key){return ComposedTest.find(rows,key,id.asText());}
    static JsonNode entity(JsonNode b,JsonNode id){return byId(b.path("entities"),id,"id");}
    static JsonNode at(JsonNode b,String file,JsonNode rows,String context,String token) {
        int start=R6BoundaryTest.anchor(source.get(file),context,token);JsonNode fileId=ComposedTest.find(b.path("source_files"),"path",file).path("id");
        List<JsonNode> found=new ArrayList<>();for(JsonNode n:rows)if(n.path("span").path("file_id").equals(fileId)&&n.path("span").path("start_original_byte").asInt()==start&&n.path("span").path("end_original_byte").asInt()==start+token.length())found.add(n);
        assertEquals(1,found.size(),context+" / "+token);return found.get(0);
    }
    static JsonNode ref(JsonNode b,String file,String context,String token){return at(b,file,p(b,file).path("references"),context,token);}
    static JsonNode named(JsonNode b,String file,String kind,String name) {
        JsonNode fileId=ComposedTest.find(b.path("source_files"),"path",file).path("id");
        for(JsonNode e:b.path("entities"))if(e.path("file_id").equals(fileId)&&e.path("kind").asText().equals(kind)&&e.path("name").asText().equals(name))return e;
        throw new AssertionError(name);
    }
    static JsonNode call(JsonNode b,String context,String token){return at(b,CLASS,b.path("invocation_sites"),context,token);}
    static void classOwners(JsonNode b) {
        for(String context:List.of("Child = class extends chooseBase()", "Klass = class extends chooseBase()")) {
            JsonNode heritage=call(b,context,"chooseBase()"),init=entity(b,heritage.path("caller_id"));
            assertEquals("INITIALIZER",init.path("kind").asText());
            assertEquals(context.startsWith("Child")?"FIELD":"PARAMETER",entity(b,init.path("owner_id")).path("kind").asText());
            assertEquals(source.get(CLASS).indexOf(context)+context.indexOf("class"),init.path("span").path("start_original_byte").asInt());
            String key=context.startsWith("Child")?"[chooseKey()] = supply()":"[chooseKey()]()";
            assertEquals(init.path("id"),call(b,key,"chooseKey()").path("caller_id"));
            JsonNode scope=byId(p(b,CLASS).path("scopes"),heritage.path("enclosing_scope_id"),"entity_id");
            assertEquals("CLASS",scope.path("scope_kind").asText());assertEquals(init.path("id"),scope.path("execution_owner_id"));
            JsonNode parent=byId(p(b,CLASS).path("scopes"),scope.path("parent_scope_id"),"entity_id");
            assertEquals("INITIALIZER",parent.path("scope_kind").asText());assertEquals(init.path("id"),parent.path("execution_owner_id"));
        }
        JsonNode fieldInit=entity(b,call(b,"[chooseKey()] = supply()","supply()").path("caller_id"));
        assertEquals("FIELD",entity(b,fieldInit.path("owner_id")).path("kind").asText());assertEquals("supply()",fieldInit.path("exact_source_slice").asText());
        JsonNode block=entity(b,call(b,"static { supply(); }","supply()").path("caller_id"));assertEquals("INITIALIZER",block.path("kind").asText());assertEquals("static { supply(); }",block.path("exact_source_slice").asText());
        for(String context:List.of("method() { return supply(); }","[chooseKey()]() { return supply(); }"))assertEquals("EXECUTABLE",entity(b,call(b,context,"supply()").path("caller_id")).path("kind").asText());
    }
    static JsonNode privateEvidence(JsonNode b,String context,String token) {
        JsonNode r=ref(b,PRIVATE,context,token);assertEquals("UNRESOLVED",r.path("resolution").path("status").asText());
        var definitions=NativeFinalization.definitions(b);
        for(JsonNode id:r.path("resolution").path("evidence_refs")){JsonNode e=definitions.get(id.asText());if(e.path("rule_id").asText().equals("PRIVATE_CLASS_CONTEXT_R7"))return e;}
        throw new AssertionError("Missing private context");
    }
    static void privateContexts(JsonNode b) {
        for(String[] row:List.of(new String[]{"class Inner {\n      read(object) { return object.#shared;","object.#shared","PrivateOuter","#shared = 1;"},new String[]{"#shared = 2;\n      read(object) { return object.#shared;","object.#shared","InnerShadow","#shared = 2;"},new String[]{"extends object.#Parent","object.#Parent","PrivateOuter","#Parent;"})) {
            JsonNode evidence=privateEvidence(b,row[0],row[1]),cls=named(b,PRIVATE,"CLASS",row[2]);
            JsonNode field=at(b,PRIVATE,b.path("entities"),row[3],row[3]);
            assertEquals(source.get(PRIVATE).indexOf("class "+row[2]),cls.path("span").path("start_original_byte").asInt());
            assertEquals(cls.path("id"),field.path("owner_id"));
            assertEquals(Set.of(cls.path("id").asText(),field.path("id").asText()),new HashSet<>(NativeFinalization.strings(evidence.path("input_ids"))).stream().filter(id->!id.startsWith("file:")).collect(java.util.stream.Collectors.toSet()));
        }
    }
    static JsonNode module(JsonNode b,String context){return at(b,DYNAMIC,p(b,DYNAMIC).path("module_occurrences"),context,"require('./dep.cjs')");}
    static JsonNode heritage(JsonNode b,String context){return at(b,DYNAMIC,p(b,DYNAMIC).path("structural_relations"),context,"Base");}
    static void partial(JsonNode q,JsonNode candidate){assertEquals("RECOVERED_PARTIAL",q.path("status").asText());assertFalse(q.has("target"));assertEquals("PARTIAL",q.path("candidate_completeness").asText());assertEquals(1,q.path("candidates").size());assertEquals(candidate,q.path("candidates").get(0).path("stable_id"));assertFalse(q.path("diagnostic_ids").isEmpty());}
    static void dynamicJoins(JsonNode b) {
        JsonNode file=ComposedTest.find(b.path("source_files"),"path","dep.cjs");
        for(String context:List.of("safe = require('./dep.cjs')","return require('./dep.cjs')")) {
            JsonNode m=module(b,context);assertEquals("RESOLVED_EXTERNAL",m.path("loader_resolution").path("status").asText());assertEquals(file.path("id"),m.path("module_resolution").path("target").path("stable_id"));
        }
        JsonNode intercepted=module(b,"maybe = require('./dep.cjs')");assertEquals("UNRESOLVED",intercepted.path("loader_resolution").path("status").asText());
        assertEquals("'./dep.cjs'",intercepted.path("specifier_raw").asText());partial(intercepted.path("module_resolution"),file.path("id"));
        JsonNode base=named(b,DYNAMIC,"CLASS","Base"),unsafe=heritage(b,"Candidate = class extends Base"),safe=heritage(b,"SafeClass = class extends Base");
        assertEquals(base.path("id"),safe.path("resolution").path("target").path("stable_id"));partial(unsafe.path("resolution"),base.path("id"));
        for(JsonNode relation:b.path("relations"))assertFalse(relation.path("source_occurrence_id").equals(intercepted.path("id")),"No trusted module mirror through with");
        JsonNode local=ref(b,DYNAMIC,"    local;","local"),decl=R6BoundaryTest.declaration(p(b,DYNAMIC),source.get(DYNAMIC),"let local = 1","local");R6BoundaryTest.target(local,decl);
        for(JsonNode occurrence:List.of(intercepted,unsafe)) {
            JsonNode candidate=null;for(JsonNode c:p(b,DYNAMIC).path("native_candidate_universe"))if(NativeFinalization.strings(c.path("output_fact_ids")).contains(occurrence.path("id").asText()))candidate=c;
            assertNotNull(candidate);JsonNode event=byId(b.path("coverage").path("events"),candidate.path("id"),"candidate_id");
            assertEquals(occurrence==intercepted?"EMITTED_UNRESOLVED":"EMITTED_PARTIAL",event.path("terminal_state").asText());assertFalse(event.path("diagnostic_ids").isEmpty());
        }
    }
    static JsonNode defaultCapture(JsonNode b) {
        JsonNode r=ref(b,DYNAMIC,"value = outside","outside"),decl=R6BoundaryTest.declaration(p(b,DYNAMIC),source.get(DYNAMIC),"const outside = 1","outside");R6BoundaryTest.target(r,decl);
        assertEquals("FUNCTION_PARAMETERS",byId(p(b,DYNAMIC).path("scopes"),r.path("enclosing_scope_id"),"entity_id").path("scope_kind").asText());
        JsonNode fn=named(b,DYNAMIC,"EXECUTABLE","defaultBeforeBodyEval");
        for(JsonNode c:p(b,DYNAMIC).path("captures"))if(c.path("capturing_executable_id").equals(fn.path("id"))&&c.path("binding_id").equals(decl.path("binding_id"))&&NativeFinalization.strings(c.path("reference_ids")).contains(r.path("id").asText()))return c;
        throw new AssertionError("Default must capture the source-anchored outer const");
    }
    @Test void initializerRootsKeepDistinctEvaluationOwners(){classOwners(bundle);}
    @Test void privateNamesUseApplicableDeclarations(){
        privateContexts(bundle);
        JsonNode escaped=ref(bundle,"private-spelling.js","return object.#x;","object.#x"),pair=ref(bundle,"private-spelling.js","return object.#pair;","object.#pair");
        var definitions=NativeFinalization.definitions(bundle);
        for(JsonNode r:List.of(escaped,pair)) {
            JsonNode context=null;for(JsonNode id:r.path("resolution").path("evidence_refs")){JsonNode e=definitions.get(id.asText());if(e.path("rule_id").asText().equals("PRIVATE_CLASS_CONTEXT_R7"))context=e;}
            assertNotNull(context);List<String> inputs=NativeFinalization.strings(context.path("input_ids"));
            assertTrue(inputs.contains(named(bundle,"private-spelling.js","CLASS",r==escaped?"EscapedOuter":"PrivatePair").path("id").asText()));
            assertEquals(r==escaped?3:4,inputs.size(),"File, declaration class, and each private declaration anchor");
        }
    }
    @Test void interceptedLoaderAndHeritageRetainOnlyCandidates()throws Exception {dynamicJoins(bundle);assertTrue(CouplingEvidence.create(bundle,"source-test").path("records").isEmpty());}
    @Test void defaultCaptureSurvivesLaterBodyEval(){defaultCapture(bundle);JsonNode body=ref(bundle,DYNAMIC,"return [value, outside]","outside");assertEquals("DYNAMIC_ENVIRONMENT",body.path("availability").asText());assertEquals("UNRESOLVED",body.path("resolution").path("status").asText());}
    @Test void semanticMutationsAndFreshValidationIndexesRejectCorruption()throws Exception {
        ObjectNode wrong=bundle.deepCopy();JsonNode caller=call(wrong,"Child = class extends chooseBase()","chooseBase()");((ObjectNode)caller).set("caller_id",namedProgram(wrong,CLASS));
        ObjectNode wrongCaller=wrong;assertThrows(AssertionError.class,()->classOwners(wrongCaller));reject(wrong,"CALLER_EXECUTION_SCOPE");
        wrong=bundle.deepCopy();JsonNode evidence=privateEvidence(wrong,"class Inner {\n      read(object) { return object.#shared;","object.#shared");ArrayNode ids=(ArrayNode)evidence.path("input_ids");
        JsonNode outer=named(wrong,PRIVATE,"CLASS","PrivateOuter").path("id");for(int i=0;i<ids.size();i++)if(ids.get(i).equals(outer))ids.set(i,named(wrong,PRIVATE,"CLASS","Inner").path("id"));
        ObjectNode wrongPrivate=wrong;assertThrows(AssertionError.class,()->privateContexts(wrongPrivate));reject(wrong,"PRIVATE_DECLARATION_CONTEXT");
        wrong=bundle.deepCopy();ObjectNode unsafe=(ObjectNode)module(wrong,"maybe = require('./dep.cjs')");JsonNode safe=module(wrong,"safe = require('./dep.cjs')");unsafe.set("loader_resolution",safe.path("loader_resolution").deepCopy());unsafe.set("module_resolution",safe.path("module_resolution").deepCopy());NativeFinalization.refresh(wrong);
        ObjectNode wrongLoader=wrong;assertThrows(AssertionError.class,()->dynamicJoins(wrongLoader));reject(wrong,"FALSELY_TRUSTED_DYNAMIC_JOIN");
        wrong=bundle.deepCopy();((ObjectNode)heritage(wrong,"Candidate = class extends Base")).set("resolution",heritage(wrong,"SafeClass = class extends Base").path("resolution").deepCopy());NativeFinalization.refresh(wrong);
        ObjectNode wrongHeritage=wrong;assertThrows(AssertionError.class,()->dynamicJoins(wrongHeritage));reject(wrong,"FALSELY_TRUSTED_DYNAMIC_JOIN");
        wrong=bundle.deepCopy();JsonNode capture=defaultCapture(wrong);Json.removeIf((ArrayNode)p(wrong,DYNAMIC).path("captures"),c->c.path("id").equals(capture.path("id")));ObjectNode lost=wrong;assertThrows(AssertionError.class,()->defaultCapture(lost));assertThrows(IllegalArgumentException.class,()->R4CoreTest.validate(lost));
        wrong=bundle.deepCopy();JsonNode cap=defaultCapture(wrong);((ObjectNode)cap).set("binding_id",R6BoundaryTest.declaration(p(wrong,DYNAMIC),source.get(DYNAMIC),"let local = 1","local").path("binding_id"));ObjectNode misbound=wrong;assertThrows(AssertionError.class,()->defaultCapture(misbound));reject(wrong,"CAPTURE_REFERENCE_TARGET");
        // Validate, mutate, validate the same object: no index may survive the call.
        wrong=bundle.deepCopy();R4CoreTest.validate(wrong);
        for(JsonNode ext:wrong.path("extensions"))if(ext.path("payload").has("evidence"))Json.removeIf((ArrayNode)ext.path("payload").path("evidence"),e->e.path("rule_id").asText().equals("WITH_ENVIRONMENT_R7"));
        reject(wrong,"DYNAMIC_HAZARD_EVIDENCE");R4CoreTest.validate(bundle);
    }
    static JsonNode namedProgram(JsonNode b,String file){for(JsonNode e:b.path("entities"))if(e.path("kind").asText().equals("PROGRAM")&&e.path("exact_source_slice").asText().equals(source.get(file)))return e.path("id");throw new AssertionError(file);}
    static void reject(ObjectNode b,String reason)throws Exception {assertEquals(reason,assertThrows(IllegalArgumentException.class,()->R4CoreTest.validate(b)).getMessage());}
}
