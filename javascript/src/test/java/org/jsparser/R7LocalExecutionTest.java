package org.jsparser;

import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;

class R7LocalExecutionTest {
    static final Path ROOT=TestSupport.root();
    static ObjectNode bundle;
    static final Map<String,String> SOURCES=new LinkedHashMap<>();
    @BeforeAll static void compose()throws Exception {
        List<DevelopmentAnalysis.Input> inputs=new ArrayList<>();
        for(String name:List.of("native-class-contexts.js","native-environments.js","source-evidence.cjs","supplement.js")) {
            String source=Files.readString(ROOT.resolve("src/test/resources/r7/"+name));SOURCES.put(name,source);
            inputs.add(new DevelopmentAnalysis.Input(name,source.getBytes(java.nio.charset.StandardCharsets.UTF_8),name.equals("native-class-contexts.js")?"MODULE":name.endsWith("cjs")?"COMMONJS":"SCRIPT",false,"."));
        }
        bundle=new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze("r7:local-execution-controls","source-defined",inputs).bundle();
        R4CoreTest.validate(bundle);
        Files.createDirectories(ROOT.resolve("target/test-output/r7/development"));Files.write(ROOT.resolve("target/test-output/r7/development/bundle.json"),Json.bytes(bundle));
    }
    static JsonNode payload(String name){return R4CoreTest.payload(bundle,name);}
    static JsonNode entity(String kind,String slice){return find(bundle.path("entities"),kind,slice);}
    static JsonNode find(JsonNode rows,String kind,String slice){for(JsonNode n:rows)if((kind==null||n.path("kind").asText().equals(kind))&&n.path("exact_source_slice").asText().equals(slice))return n;throw new AssertionError(kind+" / "+slice);}
    static JsonNode id(JsonNode rows,JsonNode id,String key){return ComposedTest.find(rows,key,id.asText());}
    static JsonNode ref(String file,String context,String token){return R6BoundaryTest.reference(payload(file),SOURCES.get(file),context,token);}
    static JsonNode declaration(String file,String context,String token){return R6BoundaryTest.declaration(payload(file),SOURCES.get(file),context,token);}
    static void target(JsonNode r,JsonNode d){assertEquals(d.path("binding_id"),r.path("resolution").path("target").path("stable_id"));}
    static JsonNode targetEntity(JsonNode ref){return id(bundle.path("entities"),ref.path("resolution").path("target").path("stable_id"),"id");}
    static JsonNode site(String context,String token){int at=SOURCES.get("native-class-contexts.js").indexOf(context)+context.indexOf(token);for(JsonNode n:bundle.path("invocation_sites"))if(n.path("span").path("start_original_byte").asInt()==at&&n.path("exact_source_slice").asText().equals(token))return n;throw new AssertionError(context);}
    @Test void fieldsAndExecutionOwnersUseOriginalAnchors()throws Exception {
        JsonNode p=payload("native-class-contexts.js");
        for(JsonNode f:bundle.path("source_files"))assertEquals("PARSED_FULL",f.path("parse_status").asText());
        JsonNode instance=entity("FIELD","field = provide();"),stat=entity("FIELD","static field = provide();");assertNotEquals(instance.path("id"),stat.path("id"));
        assertEquals(10,bundle.path("fields").size());
        for(String context:List.of("field = provide();","#secret = provide();","static field = provide();","[chooseKey()] = provide();","ready = provide();")) {
            JsonNode field=entity("FIELD",context),detail=id(bundle.path("fields"),field.path("id"),"entity_id"),initializer=id(bundle.path("entities"),detail.path("initializer_id"),"id");
            assertEquals(field.path("id"),initializer.path("owner_id"));assertEquals("provide()",initializer.path("exact_source_slice").asText());
            assertEquals(initializer.path("id"),site(context,"provide()").path("caller_id"));
        }
        JsonNode block=entity("INITIALIZER","static { const boot = provide(); this.ready = boot; }");
        assertEquals(block.path("id"),site("const boot = provide();","provide()").path("caller_id"));
        assertEquals("PROGRAM",id(bundle.path("entities"),site("[chooseKey()]","chooseKey()").path("caller_id"),"id").path("kind").asText());
        JsonNode defaultInit=id(bundle.path("entities"),site("value = provide()","provide()").path("caller_id"),"id");assertEquals("INITIALIZER",defaultInit.path("kind").asText());assertEquals("PARAMETER",id(bundle.path("entities"),defaultInit.path("owner_id"),"id").path("kind").asText());
        JsonNode cls=id(bundle.path("entities"),block.path("owner_id"),"id");JsonNode sequence=null;for(JsonNode seq:p.path("ordered_sequences"))if(seq.path("kind").asText().equals("CLASS_MEMBERS")&&seq.path("span").path("start_original_byte").asInt()>SOURCES.get("native-class-contexts.js").indexOf("class Derived")&&seq.path("member_ids").size()==10)sequence=seq;
        assertNotNull(sequence);assertEquals(block.path("id"),sequence.path("member_ids").get(4));
        assertEquals(1,java.util.stream.StreamSupport.stream(bundle.path("executables").spliterator(),false).filter(e->e.path("executable_kind").asText().equals("CONSTRUCTOR")).count());
        JsonNode privateA=entity("FIELD","#secret = provide();"),privateB=entity("FIELD","#secret = 1;");assertNotEquals(privateA.path("owner_id"),privateB.path("owner_id"));
        for(JsonNode e:bundle.path("entities"))if(e.path("kind").asText().equals("CLASS")&&e.path("exact_source_slice").asText().equals("class { ready = provide(); }"))assertEquals("ANONYMOUS",e.path("name_status").asText());
        target(ref("native-class-contexts.js","return Inner;","Inner"),declaration("native-class-contexts.js","class Inner","Inner"));
        for(JsonNode f:bundle.path("fields"))if(f.path("exact_source_slice").asText().equals("uninitialized;"))assertFalse(f.has("initializer_id"));
        assertFalse(p.path("bindings").toString().contains("captureName"));
        for(String slice:List.of("method() { return this; }","static method() { return this; }")) {JsonNode e=entity("EXECUTABLE",slice),detail=id(bundle.path("executables"),e.path("id"),"entity_id");assertEquals(slice.startsWith("static"),detail.path("static").asBoolean());assertEquals(slice.startsWith("static")?"CLASS_CONSTRUCTOR":"CLASS_PROTOTYPE",detail.path("home_object_kind").asText());}
        JsonNode computed=entity("FIELD","[chooseKey()] = provide();");assertEquals("COMPUTED",id(bundle.path("fields"),computed.path("id"),"entity_id").path("key").path("kind").asText());
    }
    @Test void environmentsAvailabilityAndHazardsAreQualified()throws Exception {
        String file="native-environments.js";
        JsonNode thisArrow=ref(file,"[this, arguments[0], value]","this"),argsArrow=ref(file,"[this, arguments[0], value]","arguments"),argsInner=ref(file,"[this, arguments[0]]","arguments");
        JsonNode ordinary=entity("EXECUTABLE",SOURCES.get(file).substring(SOURCES.get(file).indexOf("function ordinary"),SOURCES.get(file).indexOf("function strictScope")-1));
        assertEquals(ordinary.path("id"),targetEntity(thisArrow).path("implicit_anchor_id"));assertEquals(ordinary.path("id"),targetEntity(argsArrow).path("implicit_anchor_id"));assertNotEquals(targetEntity(argsArrow).path("id"),targetEntity(argsInner).path("id"));
        for(JsonNode e:bundle.path("entities"))if(e.path("origin").asText().equals("LANGUAGE_IMPLICIT")){assertFalse(e.has("span"));assertFalse(e.has("name"));}
        JsonNode self=ref(file,"= self;","self");
        target(self,declaration(file,"const self = self;","self"));assertEquals("TEMPORAL_DEAD_ZONE",self.path("availability").asText());
        JsonNode delayed=ref(file,"() => later","later");target(delayed,declaration(file,"let later = 3","later"));assertEquals("UNKNOWN",delayed.path("availability").asText());
        JsonNode inside=ref(file,"inside; outerName;","inside"),outer=ref(file,"inside; outerName;","outerName");target(inside,declaration(file,"let inside = 1","inside"));assertEquals("AVAILABLE",inside.path("availability").asText());assertEquals("DYNAMIC_ENVIRONMENT",outer.path("availability").asText());assertEquals("UNRESOLVED",outer.path("resolution").path("status").asText());
        int eval=0;for(JsonNode s:payload(file).path("scopes"))if(s.path("dynamic_binding_hazard").asText().equals("DIRECT_EVAL"))eval++;assertEquals(1,eval);
        for(JsonNode s:payload(file).path("scopes"))if(!s.path("scope_kind").asText().equals("PROGRAM")){JsonNode e=id(bundle.path("entities"),s.path("entity_id"),"id");String text=e.path("exact_source_slice").asText();if(text.contains("return function inherited")||text.contains("function inherited"))assertEquals("STRICT",s.path("strictness").asText());}
        for(JsonNode s:payload("supplement.js").path("scopes"))if(s.path("scope_kind").asText().equals("CLASS"))assertEquals("STRICT",s.path("strictness").asText());
        JsonNode superRef=ref("native-class-contexts.js","this.field, super.method()","super");assertEquals("LANGUAGE_IMPLICIT",targetEntity(superRef).path("origin").asText());
        Set<String> kinds=new HashSet<>();for(JsonNode c:payload("native-class-contexts.js").path("captures"))kinds.add(c.path("capture_kind").asText());assertTrue(kinds.containsAll(Set.of("LEXICAL_THIS","LEXICAL_ARGUMENTS","LEXICAL_SUPER")));
        target(ref("supplement.js","return retained;","retained"),declaration("supplement.js","const retained = 1","retained"));assertEquals("DYNAMIC_ENVIRONMENT",ref("supplement.js","(value) retained;","retained").path("availability").asText());
        for(JsonNode s:payload("supplement.js").path("scopes"))if(s.path("scope_kind").asText().equals("FUNCTION_BODY")&&id(bundle.path("entities"),s.path("entity_id"),"id").path("exact_source_slice").asText().equals("{ (eval)(code); }"))assertEquals("DIRECT_EVAL",s.path("dynamic_binding_hazard").asText());
    }
    @Test void memberWritesAndSourceSyntaxRemainOrdered()throws Exception {
        JsonNode p=payload("native-class-contexts.js");List<JsonNode> groups=new ArrayList<>();for(JsonNode s:p.path("ordered_sequences"))if(s.path("kind").asText().equals("MEMBER_WRITES"))groups.add(s);assertEquals(4,groups.size());
        for(String text:List.of("Derived.prototype.extra = assigned;\nDerived.extra = assigned","object.same = 1; object.same = 2")) {JsonNode seq=find(p.path("ordered_sequences"),"MEMBER_WRITES",text);assertEquals(2,seq.path("member_ids").size());}
        JsonNode assigned=entity("EXECUTABLE","function assigned() { return this; }");assertEquals("PROGRAM",id(bundle.path("entities"),assigned.path("owner_id"),"id").path("kind").asText());assertFalse(id(bundle.path("executables"),assigned.path("id"),"entity_id").has("home_object_id"));
        JsonNode lit=payload("source-evidence.cjs");assertNotNull(find(lit.path("literals"),"NULL","null"));assertNotNull(find(lit.path("literals"),"BIGINT","9007199254740993n"));assertNotNull(find(lit.path("literals"),"NUMBER","1.25"));
        assertEquals("UTF16_CODE_UNITS",find(lit.path("literals"),"STRING","'\\uD800'").path("string_value").path("representation").asText());assertEquals(55296,find(lit.path("literals"),"STRING","'\\uD800'").path("string_value").path("code_units").get(0).asInt());
        assertNotNull(find(lit.path("literals"),"REGEXP","/(?<captureName>a)/u"));assertFalse(lit.path("bindings").toString().contains("captureName"));assertNotNull(find(lit.path("literals"),"TEMPLATE_CHUNK","raw "));
        assertEquals("TYPEOF",ref("source-evidence.cjs","typeof missing","missing").path("access").asText());assertEquals("DELETE",ref("source-evidence.cjs","delete object.same","object.same").path("access").asText());
        assertTrue(java.util.stream.StreamSupport.stream(bundle.path("comment_facts").spliterator(),false).anyMatch(c->c.path("comment_kind").asText().equals("SHEBANG")));
        JsonNode sequence=find(lit.path("ordered_sequences"),"OBJECT_MEMBERS","{ same: 1, ...{}, same: 2 }");List<String> expected=List.of("same: 1","...{}","same: 2");for(int i=0;i<expected.size();i++)assertEquals(expected.get(i),id(lit.path("property_occurrences"),sequence.path("member_ids").get(i),"id").path("exact_source_slice").asText());
    }
    @Test void nativeMutationsRejectWrongOwnersEnvironmentsAndOrder()throws Exception {
        ObjectNode wrong=bundle.deepCopy();JsonNode original=site("field = provide();","provide()");((ObjectNode)id(wrong.path("invocation_sites"),original.path("id"),"id")).set("caller_id",entity("PROGRAM",SOURCES.get("native-class-contexts.js")).path("id"));reject(wrong);
        wrong=bundle.deepCopy();ObjectNode field=(ObjectNode)id(wrong.path("fields"),entity("FIELD","static field = provide();").path("id"),"entity_id");field.set("entity_id",entity("FIELD","field = provide();").path("id"));reject(wrong);
        wrong=bundle.deepCopy();ObjectNode method=null;for(JsonNode m:wrong.path("executables"))if(m.path("static").asBoolean()&&m.has("home_object_kind"))method=(ObjectNode)m;assertNotNull(method);method.put("home_object_kind","CLASS_PROTOTYPE");reject(wrong);
        wrong=bundle.deepCopy();JsonNode arrow=ref("native-environments.js","[this, arguments[0], value]","arguments"),inner=ref("native-environments.js","[this, arguments[0]]","arguments");((ObjectNode)id(R4CoreTest.payload(wrong,"native-environments.js").path("references"),arrow.path("id"),"id").path("resolution")).set("target",inner.path("resolution").path("target"));reject(wrong);
        wrong=bundle.deepCopy();JsonNode outer=ref("native-environments.js","inside; outerName;","outerName");ObjectNode dynamic=(ObjectNode)id(R4CoreTest.payload(wrong,"native-environments.js").path("references"),outer.path("id"),"id");((ObjectNode)dynamic.path("resolution")).put("candidate_completeness","COMPLETE");reject(wrong);
        wrong=bundle.deepCopy();JsonNode seq=find(R4CoreTest.payload(wrong,"native-class-contexts.js").path("ordered_sequences"),"MEMBER_WRITES","object.same = 1; object.same = 2");ArrayNode ids=(ArrayNode)seq.path("member_ids");JsonNode first=ids.get(0);ids.set(0,ids.get(1));ids.set(1,first);reject(wrong);
        wrong=bundle.deepCopy();JsonNode merged=find(R4CoreTest.payload(wrong,"native-class-contexts.js").path("ordered_sequences"),"MEMBER_WRITES","Derived.prototype.extra = assigned;\nDerived.extra = assigned");((ArrayNode)merged.path("member_ids")).add(find(payload("native-class-contexts.js").path("ordered_sequences"),"MEMBER_WRITES","object.same = 1; object.same = 2").path("member_ids").get(0));reject(wrong);
        wrong=bundle.deepCopy();JsonNode privateA=entity("FIELD","#secret = provide();"),privateB=entity("FIELD","#secret = 1;");((ObjectNode)id(wrong.path("entities"),privateB.path("id"),"id")).set("owner_id",privateA.path("owner_id"));reject(wrong);
        wrong=bundle.deepCopy();ObjectNode cap=(ObjectNode)R4CoreTest.payload(wrong,"native-class-contexts.js").path("captures").get(0);((ArrayNode)cap.path("crossed_scope_ids")).remove(0);reject(wrong);
        wrong=bundle.deepCopy();for(JsonNode scope:R4CoreTest.payload(wrong,"native-environments.js").path("scopes"))if(scope.path("dynamic_binding_hazard").asText().equals("WITH"))((ObjectNode)scope).put("dynamic_binding_hazard","NONE");reject(wrong);
        ObjectNode known=payload("native-environments.js").deepCopy();JsonNode expectedInside=ref("native-environments.js","inside; outerName;","inside");((ObjectNode)id(known.path("references"),expectedInside.path("id"),"id").path("resolution")).remove("target");assertThrows(AssertionError.class,()->target(id(known.path("references"),expectedInside.path("id"),"id"),declaration("native-environments.js","let inside = 1","inside")));
    }
    @Test void balancedSourceLossAndUnsupportedAdmissionStayVisible()throws Exception {
        String text="class A { field = make(); static { make(); } method() {} }";
        var keys=new org.jsparser.identity.Keys();String file="file:"+"1".repeat(64),context="context:"+"2".repeat(64),region="region:"+"3".repeat(64),unit="parse-unit:"+"4".repeat(64);
        var input=new WorkerSession.Input("tiny.js",file,context,region,unit,text,"MODULE",false,text.getBytes(java.nio.charset.StandardCharsets.UTF_8),0);
        var session=new WorkerSession(ROOT,TestSupport.node());var output=session.run("ANALYZE_UNIT","SEMANTIC",List.of(input));
        Map<String,String> dimensions=new HashMap<>();for(JsonNode f:Json.read(ROOT.resolve("src/main/resources/contracts/rc1/FAMILY_REGISTRY_RC1_EN.json"),1048576).path("family_rules"))dimensions.put(f.path("family").asText(),f.path("dimension").asText());
        for(String victim:List.of("FIELD","INITIALIZER")) {
            List<JsonNode> lines=new ArrayList<>();output.lines().forEach(l->lines.add(l.deepCopy()));boolean changed=false;
            for(JsonNode line:lines){JsonNode r=line.path("record");if(!changed&&r.path("record_kind").asText().equals("ENTITY")&&r.path("value").path("kind").asText().equals(victim)&&(!victim.equals("INITIALIZER")||r.path("value").path("exact_source_slice").asText().startsWith("static"))){ObjectNode value=(ObjectNode)r.path("value");int start=text.indexOf("method()");value.set("span",Json.obj("local_span",Json.obj("start_utf16",start,"end_utf16",start+11)));value.put("exact_source_slice",text.substring(start,start+11));changed=true;}}
            assertTrue(changed);assertEquals(output.lines().size(),lines.size());
            var decoder=new ProjectionDecoder(org.jsparser.source.SourceDocument.decode(file,text.getBytes(java.nio.charset.StandardCharsets.UTF_8),"UTF-8"),context,region,unit,0,text.length(),keys,R4CoreTest.schema().path("$defs"),Set.of(file,context,region,unit),lines);decoder.decode();
            assertTrue(assertThrows(IllegalArgumentException.class,()->CandidateClosure.close(decoder,keys,dimensions)).getMessage().contains("INDEPENDENT_OCCURRENCE_MISSING_OR_WRONG_OWNER"));
        }
        var rejected=R4CoreTest.analyze(new DevelopmentAnalysis.Input("strict-with.js","with (object) { name; }".getBytes(java.nio.charset.StandardCharsets.UTF_8),"MODULE",false,"."),new DevelopmentAnalysis.Input("unsupported.js","const view = <Thing />;".getBytes(java.nio.charset.StandardCharsets.UTF_8),"MODULE",true,"."));R4CoreTest.validate(rejected.bundle());
        assertEquals("PARSED_FAILED",ComposedTest.find(rejected.bundle().path("source_files"),"path","strict-with.js").path("parse_status").asText());assertTrue(R4CoreTest.payload(rejected.bundle(),"strict-with.js").path("declarations").isEmpty());
        // R12 deliberately supports JSX tags; the strict-with rejection and source-loss mutations above remain.
        JsonNode component=ComposedTest.find(R4CoreTest.payload(rejected.bundle(),"unsupported.js").path("references"),"requested_name","Thing");
        assertEquals("JSX_COMPONENT",component.path("reference_kind").asText());assertFalse(component.path("resolution").has("target"));
        assertEquals("PARSED_FULL",ComposedTest.find(rejected.bundle().path("source_files"),"path","unsupported.js").path("parse_status").asText());
    }
    static void reject(ObjectNode b)throws Exception{assertThrows(IllegalArgumentException.class,()->R4CoreTest.validate(b));}
}
