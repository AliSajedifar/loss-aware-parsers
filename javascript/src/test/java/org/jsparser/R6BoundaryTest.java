package org.jsparser;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.jsparser.common.Hashing;

class R6BoundaryTest {
    static final Path ROOT=TestSupport.root();
    static DevelopmentAnalysis.Input input(String name)throws Exception{return new DevelopmentAnalysis.Input(name,Files.readAllBytes(ROOT.resolve("src/test/resources/r6").resolve(name)),"MODULE",false,".");}
    static DevelopmentAnalysis.Output analyze(String... names)throws Exception {
        List<DevelopmentAnalysis.Input> inputs=new ArrayList<>();for(String name:names)inputs.add(input(name));
        return new DevelopmentAnalysis(ROOT,TestSupport.node()).analyze("r6:boundary-controls","source-defined",inputs);
    }
    static void evidence(String name,JsonNode data)throws Exception {
        Path dir=ROOT.resolve(System.getProperty("r6.evidence","target/test-output/r6/development"));Files.createDirectories(dir);Files.write(dir.resolve(name),Json.bytes(data));
    }
    static String source(String name)throws Exception{return Files.readString(ROOT.resolve("src/test/resources/r6").resolve(name));}
    static int anchor(String text,String context,String token){int start=text.indexOf(context);assertTrue(start>=0,context);int relative=context.indexOf(token);assertTrue(relative>=0,token);return text.substring(0,start+relative).getBytes(StandardCharsets.UTF_8).length;}
    static JsonNode reference(JsonNode p,String text,String context,String token){int at=anchor(text,context,token);return R4CoreTest.reference(p,at,at+token.getBytes(StandardCharsets.UTF_8).length);}
    static JsonNode declaration(JsonNode p,String text,String context,String token){int at=anchor(text,context,token);for(JsonNode d:p.path("declarations"))if(d.path("kind").asText().equals("BINDING_DECLARATION")&&d.path("span").path("start_original_byte").asInt()==at)return d;throw new AssertionError("Missing authored binding declaration at "+at);}
    static void target(JsonNode reference,JsonNode declaration){assertEquals(declaration.path("binding_id"),reference.path("resolution").path("target").path("stable_id"),"Reference must target the independently specified declaration anchor");}
    static JsonNode entity(JsonNode b,JsonNode id){return ComposedTest.find(b.path("entities"),"id",id.asText());}

    @Test void escapedSpellingsPreserveSemanticBindingsAndIntegrity()throws Exception {
        String name="escaped-identifiers.js",text=source(name);DevelopmentAnalysis.Output out;
        try {out=analyze(name,"spelling-controls.js","invalid-escape.js","invalid-reserved.js","invalid-identifier.js");}catch(Exception failure) {
            evidence("C01-outcome.json",Json.obj("outcome","PIPELINE_EXCEPTION","exception",failure.getClass().getName(),"message",failure.getMessage(),"source_sha256",Hashing.sha256Hex(input(name).bytes())));throw failure;
        }
        ObjectNode b=out.bundle();R4CoreTest.validate(b);JsonNode p=R4CoreTest.payload(b,name);
        JsonNode a=declaration(p,text,"let \\u0061","\\u0061"),param=declaration(p,text,"value: \\u0062","\\u0062");
        assertEquals("a",entity(b,a.path("binding_id")).path("name").asText());assertEquals("b",entity(b,param.path("binding_id")).path("name").asText());
        assertEquals("\\u0061",a.path("exact_source_slice").asText());assertEquals("\\u0062",param.path("exact_source_slice").asText());
        target(reference(p,text,"\na;","a"),a);target(reference(p,text,"= a})","a"),a);target(reference(p,text,"return b;","b"),param);
        JsonNode assigned=reference(p,text,"({value: \\u0061}","\\u0061");target(assigned,a);assertEquals("WRITE",assigned.path("access").asText());assertEquals("\\u0061",assigned.path("exact_source_slice").asText());
        JsonNode repeat1=declaration(p,text,"var repeated;","repeated"),repeat2=declaration(p,text,"var \\u0072epeated;","\\u0072epeated");assertNotEquals(repeat1.path("id"),repeat2.path("id"));assertEquals(repeat1.path("binding_id"),repeat2.path("binding_id"));
        ObjectNode wrong=b.deepCopy();((ObjectNode)entity(wrong,a.path("binding_id"))).put("name","wrong");assertThrows(Exception.class,()->NativeValidation.validate(wrong,R4CoreTest.schema()));
        ObjectNode wrongTarget=b.deepCopy();JsonNode wrongPayload=R4CoreTest.payload(wrongTarget,name);((ObjectNode)ComposedTest.find(wrongPayload.path("patterns"),"id",a.path("pattern_id").asText())).set("binding_id",param.path("binding_id"));assertThrows(Exception.class,()->NativeValidation.validate(wrongTarget,R4CoreTest.schema()));
        String extraName="spelling-controls.js",extraText=source(extraName);JsonNode extra=R4CoreTest.payload(b,extraName);
        JsonNode c=declaration(extra,extraText,"let \\u{63}","\\u{63}"),upper=declaration(extra,extraText,"let \\u{1D49C}","\\u{1D49C}");target(reference(extra,extraText,"\nc;","c"),c);target(reference(extra,extraText,"\n𝒜;","𝒜"),upper);
        JsonNode globalA=declaration(extra,extraText,"let a = 0","a"),innerA=declaration(extra,extraText,"let \\u0061","\\u0061");assertNotEquals(globalA.path("binding_id"),innerA.path("binding_id"));target(reference(extra,extraText,"return a;","a"),innerA);
        JsonNode decomposed=declaration(extra,extraText,"let e\\u0301","e\\u0301"),composed=declaration(extra,extraText,", \\u00e9 =","\\u00e9");assertNotEquals(decomposed.path("binding_id"),composed.path("binding_id"));assertEquals("é",entity(b,decomposed.path("binding_id")).path("name").asText());assertEquals("é",entity(b,composed.path("binding_id")).path("name").asText());
        ObjectNode wrongOwner=b.deepCopy();JsonNode ownerPayload=R4CoreTest.payload(wrongOwner,extraName);((ObjectNode)ComposedTest.find(ownerPayload.path("patterns"),"id",globalA.path("pattern_id").asText())).set("binding_id",innerA.path("binding_id"));assertEquals("PATTERN_BINDING_OWNER",assertThrows(IllegalArgumentException.class,()->NativeValidation.validate(wrongOwner,R4CoreTest.schema())).getMessage());
        ObjectNode missingDeclaration=b.deepCopy();JsonNode missingPayload=R4CoreTest.payload(missingDeclaration,name);((ObjectNode)ComposedTest.find(missingPayload.path("declarations"),"id",a.path("id").asText())).set("pattern_id",param.path("pattern_id"));assertThrows(Exception.class,()->NativeValidation.validate(missingDeclaration,R4CoreTest.schema()));
        for(String invalid:List.of("invalid-escape.js","invalid-reserved.js","invalid-identifier.js")) {
            assertEquals("PARSED_FAILED",ComposedTest.find(b.path("source_files"),"path",invalid).path("parse_status").asText());JsonNode failed=R4CoreTest.payload(b,invalid);assertTrue(failed.path("declarations").isEmpty());assertTrue(failed.path("bindings").isEmpty());
            assertTrue(b.path("diagnostics").findValuesAsText("code").contains("JS-PARSE-ERROR"));assertFalse(failed.path("parse_units").get(0).path("diagnostic_ids").isEmpty());
        }
        evidence("C01-outcome.json",Json.obj("outcome","PASS","source_sha256",Hashing.sha256Hex(input(name).bytes()),"escaped_a_declaration",a,"escaped_parameter_declaration",param,"escaped_assignment",assigned,"repeated_declarations",Json.arr(repeat1,repeat2),"input_bindings",out.inputBindings()));
    }

    @Test void nestedCatchDefaultsRespectNativeParameterAndBodyTargets()throws Exception {
        String name="nested-catch-default.js",text=source(name);var out=analyze(name,"catch-shadow-controls.js");ObjectNode b=out.bundle();R4CoreTest.validate(b);JsonNode p=R4CoreTest.payload(b,name);
        JsonNode outer=declaration(p,text,"const scopeValue","scopeValue"),body=declaration(p,text,"var scopeValue","scopeValue"),parameter=declaration(p,text,"nested(value","value"),caught=declaration(p,text,"{ caughtSelf =","caughtSelf");
        JsonNode init=reference(p,text,"value = scopeValue","scopeValue"),bodyUse=reference(p,text,"return value + scopeValue","scopeValue"),valueUse=reference(p,text,"return value +","value"),self=reference(p,text,"= caughtSelf }","caughtSelf");
        evidence("C02-targets.json",Json.obj("source_sha256",Hashing.sha256Hex(input(name).bytes()),"expected_outer_declaration",outer,"expected_body_declaration",body,"actual_default_reference",init,"actual_body_reference",bodyUse,"parameter_reference",valueUse,"direct_catch_reference",self,"captures",p.path("captures"),"input_bindings",out.inputBindings()));
        assertNotEquals(outer.path("binding_id"),body.path("binding_id"));target(init,outer);target(bodyUse,body);target(valueUse,parameter);target(self,caught);assertEquals("ORDER_DEPENDENT",self.path("availability").asText());
        assertEquals("FUNCTION_PARAMETERS",ComposedTest.find(p.path("scopes"),"entity_id",init.path("enclosing_scope_id").asText()).path("scope_kind").asText());
        assertEquals("FUNCTION_BODY",ComposedTest.find(p.path("scopes"),"entity_id",bodyUse.path("enclosing_scope_id").asText()).path("scope_kind").asText());
        JsonNode nested=ComposedTest.executable(b,"nested");boolean captured=false;for(JsonNode c:p.path("captures"))if(c.path("capturing_executable_id").equals(nested.path("id"))&&c.path("binding_id").equals(outer.path("binding_id")))for(JsonNode id:c.path("reference_ids"))if(id.equals(init.path("id")))captured=true;assertTrue(captured);
        ObjectNode wrong=init.deepCopy();((ObjectNode)wrong.path("resolution").path("target")).set("stable_id",body.path("binding_id"));assertThrows(AssertionError.class,()->target(wrong,outer));
        String shadowName="catch-shadow-controls.js",shadowText=source(shadowName);JsonNode shadow=R4CoreTest.payload(b,shadowName);
        JsonNode shadowParameter=declaration(shadow,shadowText,"localName(first =","first"),localName=declaration(shadow,shadowText,"function localName(","localName");
        target(reference(shadow,shadowText,"second = first","first"),shadowParameter);target(reference(shadow,shadowText,"again = localName","localName"),localName);
        assertNotEquals(declaration(shadow,shadowText,"const first =","first").path("binding_id"),shadowParameter.path("binding_id"));assertNotEquals(declaration(shadow,shadowText,", localName = 8","localName").path("binding_id"),localName.path("binding_id"));
        evidence("C02-assertions.json",Json.obj("outcome","PASS","default_targets_program_const",true,"body_targets_own_var",true,"direct_catch_order_dependent",true,"default_source_capture",captured,"wrong_body_target_rejected",true,"nested_parameter_and_local_name_targets",true));
    }
}
