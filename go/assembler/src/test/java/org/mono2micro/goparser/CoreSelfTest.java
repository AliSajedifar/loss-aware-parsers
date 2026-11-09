package org.mono2micro.goparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.mono2micro.parser.contract.*;
import org.mono2micro.parser.identity.*;
import static org.mono2micro.goparser.Json.*;

/** Small explicit transport tests. These do not claim to have run the Go extractor. */
public final class CoreSelfTest {
    private static int checks;
    private static final String REV=Hashing.sha256Hex("self-test-assembler");
    private record Fixture(JsonNode input,List<JsonNode> facts) {}
    @FunctionalInterface private interface Action { void run() throws Exception; }
    private static void expectReject(String name,Class<? extends Exception> type,String message,Action action)throws Exception{try{action.run();}catch(Exception e){if(!type.isInstance(e)||e.getMessage()==null||!e.getMessage().contains(message))throw new AssertionError("wrong rejection for "+name,e);checks++;System.out.println("PASS reject "+name+": "+e.getMessage());return;}throw new AssertionError("accepted "+name);}
    private static void check(boolean condition,String name){if(!condition)throw new AssertionError(name);checks++;System.out.println("PASS "+name);}
    private static ObjectNode key(String c,String kind,Object... ingredients){ObjectNode in=obj(ingredients);in.put("context",c);return obj("kind",kind,"ingredients",in);}
    private static ObjectNode ref(JsonNode key){return obj("scope","LOCAL","key",key);}
    private static ObjectNode span(JsonNode file,int a,int b){return obj("file",ref(file),"start",a,"end",b);}
    private static ObjectNode record(String family,JsonNode key,JsonNode data){return obj("family",family,"key",key,"data",data);}
    private static Fixture fixture(){
        String source="package p\nfunc F() { G() }\nfunc G() {}\n";byte[] src=source.getBytes(StandardCharsets.UTF_8);
        JsonNode inv=obj("path","p.go","sha256",Hashing.sha256Hex(src),"byte_length",src.length,"entry_kind","REGULAR");
        JsonNode input=obj("format_version","go-facts-v1","repository",obj("identity","example.invalid/test","revision","synthetic-transport-test","tree_sha256",Hashing.sha256Hex(bytes(inv))),"module",obj("root",".","path","example.invalid/test","go_directive","1.23"),
                "build",obj("go_version","go1.27.1","go_binary_sha256","0".repeat(64),"x_tools_version","v0.50.0","goos","linux","goarch","amd64","tags",array(),"cgo_enabled",false,"tests",false,"go_work","OFF","dependency_mode","MOD_READONLY","compiler",obj("status","NOT_USED")),
                "extractor",obj("revision","synthetic-test-only","configuration_sha256","0".repeat(64),"meaning_version","go-extraction-v1"),"scope",obj("policy","go-production-authored-files-v1","overrides",array()),"files",List.of(inv),"dependencies",array());
        String c=Hashing.sha256Hex(bytes(input));JsonNode pkg=key(c,"go-package","import_path","example.invalid/test"),file=key(c,"go-file","path","p.go");
        JsonNode f=key(c,"go-decl","file",obj("key",file),"start",10,"end",26,"declaration_kind","FUNCTION","slot",0),g=key(c,"go-decl","file",obj("key",file),"start",27,"end",38,"declaration_kind","FUNCTION","slot",0);
        // Offsets below are validated against exact source, independent of the allocation algorithm.
        int fEnd=source.indexOf("\nfunc G"),gStart=source.indexOf("func G"),gEnd=src.length-1;
        ((ObjectNode)f.get("ingredients")).put("end",fEnd);((ObjectNode)g.get("ingredients")).put("start",gStart).put("end",gEnd);
        JsonNode diagnostic=key(c,"go-diagnostic","anchor",obj("key",file),"code","UNSUPPORTED_NATIVE_FACT","start",0,"end",src.length,"ordinal",0);
        ArrayNode categories=array();for(String cat:List.of("DECLARATION","CALL_EXPR","ACCESS","TYPE_USE","IDENTIFIER","COMMENT","TAG","IMPORT")){int n=cat.equals("DECLARATION")?2:cat.equals("CALL_EXPR")?1:0;categories.add(obj("category",cat,"observed",n,"emitted",n,"excluded",0,"unavailable",0,"reasons",array()));}
        List<JsonNode> rows=new ArrayList<>();
        rows.add(record("package",pkg,obj("import_path","example.invalid/test","name","p","module_root",".","status","PARTIAL","diagnostic_refs",List.of(ref(diagnostic)))));
        rows.add(record("file",file,obj("path","p.go","sha256",Hashing.sha256Hex(src),"byte_length",src.length,"role","PRODUCTION","membership","ACTIVE","semantic_inclusion","SELECTED","origin","AUTHORED","parse_status","OK","diagnostic_refs",List.of(ref(diagnostic)),"inventory",obj("status","PARTIAL","categories",categories),"package",ref(pkg),"content_base64",Base64.getEncoder().encodeToString(src))));
        for(var pair:List.of(Map.entry("F",f),Map.entry("G",g))){JsonNode k=pair.getValue();int a=k.get("ingredients").get("start").intValue(),b=k.get("ingredients").get("end").intValue();rows.add(record("declaration",k,obj("kind","FUNCTION","display_name",pair.getKey(),"name",pair.getKey(),"name_span",span(file,a+5,a+6),"owner",ref(pkg),"file",ref(file),"span",span(file,a,b),"origin","AUTHORED","diagnostic_refs",array(),"type_status","NOT_APPLICABLE","written_signature_status","KNOWN","written_signature","func "+pair.getKey()+"()","signature_status","KNOWN","signature","func()","parameters",array(),"results",array(),"type_parameters",array(),"body_state","SOURCE_BODY")));}
        int callStart=source.indexOf("G()");JsonNode call=key(c,"go-occurrence","file",obj("key",file),"start",callStart,"end",callStart+3,"occurrence_kind","CALL","slot",0);
        rows.add(record("occurrence",call,obj("kind","CALL","file",ref(file),"span",span(file,callStart,callStart+3),"owner",ref(f),"diagnostic_refs",array(),"classification_basis","CALLABLE_OBJECT","call_mode","ORDINARY","argument_count",0,"binding",obj("status","BOUND","target",ref(g)),"dispatch",obj("kind","DIRECT","status","STATIC_DECLARATION"))));
        rows.add(record("diagnostic",diagnostic,obj("code","UNSUPPORTED_NATIVE_FACT","severity","ERROR","stage","EXTRACT","anchor",ref(file),"span",span(file,0,src.length),"related_refs",array(),"affects_required_semantics",true)));
        return new Fixture(input,rows);
    }
    private static void transport(Path dir,Fixture f)throws Exception{
        Files.createDirectory(dir);write(dir.resolve("input.json"),f.input());var b=new java.io.ByteArrayOutputStream();for(JsonNode r:f.facts()){b.write(bytes(r));b.write('\n');}byte[] facts=b.toByteArray();Files.write(dir.resolve("facts.ndjson"),facts);
        write(dir.resolve("complete.json"),obj("version","go-facts-completion-v1","input_sha256",Hashing.sha256Hex(bytes(f.input())),"facts_sha256",Hashing.sha256Hex(facts),"facts_bytes",facts.length,"record_counts",Assembler.counts(f.facts()),"transport_status","COMPLETE","semantic_status","PARTIAL","producer_exit_code",0));
    }
    private static ObjectNode named(JsonNode root,String name){for(JsonNode r:root.get("records"))if(r.get("data").path("name").asText().equals(name))return (ObjectNode)r;throw new AssertionError(name);}
    private static ObjectNode occurrence(JsonNode root){for(JsonNode r:root.get("records"))if(r.path("family").asText().equals("occurrence"))return (ObjectNode)r;throw new AssertionError();}
    private static void valid(JsonNode root,JsonNode input,String name){JsonNode r=Validator.report(bytes(root),input);check(r.path("status").asText().equals("VALID"),name+" "+r.path("errors"));}
    private static void invalid(JsonNode root,JsonNode input,String name,String category,String detail){invalidReport(Validator.report(bytes(root),input),name,category,detail);}
    private static void invalidReport(JsonNode r,String name,String category,String detail){check(r.path("status").asText().equals("INVALID")&&r.path("errors").path(0).path("code").asText().equals(category)&&r.path("errors").path(0).path("detail").asText().contains(detail),name+" "+r.path("errors"));}
    private static void reidentify(ObjectNode row){SemanticKey sk=NativeKeys.semantic(row.get("key"),str(row.get("key").get("ingredients"),"context"),v->str(v,"id"),true);row.put("semantic_key",sk.canonicalString());row.put("id",new IdentityService().idFor(sk).value());}
    private static void transportCases(Path work,Fixture f)throws Exception{
        byte[] original=Files.readAllBytes(work.resolve("facts-a/facts.ndjson"));
        for(String name:List.of("empty","blank","utf8","duplicate-field","trailing-token","digest","length","counts","changed-stream","read-failure","close-failure")){
            Path source=work.resolve("transport-"+name), output=work.resolve("rejected-"+name);
            transport(source,f);
            byte[] content=original.clone();
            Class<? extends Exception> type=IllegalArgumentException.class;
            String detail="INCOMPLETE: consumed facts bytes/hash";
            Assembler.FactsOpener opener=Files::newInputStream;
            if(name.equals("empty")){content=new byte[0];detail="INCOMPLETE: final NDJSON LF";}
            if(name.equals("blank")){content=("\n"+new String(original,StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);detail="SHAPE: blank NDJSON line";}
            if(name.equals("utf8")){content[0]=(byte)0xff;type=java.nio.charset.MalformedInputException.class;detail="Input length";}
            if(name.equals("duplicate-field")){content=("{\"family\":\"package\","+new String(original,StandardCharsets.UTF_8).substring(1)).getBytes(StandardCharsets.UTF_8);type=com.fasterxml.jackson.core.JsonParseException.class;detail="Duplicate field";}
            if(name.equals("trailing-token")){content=new String(original,StandardCharsets.UTF_8).replaceFirst("\n"," {}\n").getBytes(StandardCharsets.UTF_8);type=com.fasterxml.jackson.databind.exc.MismatchedInputException.class;detail="Trailing token";}
            ObjectNode completion=(ObjectNode)read(source.resolve("complete.json"));
            if(name.equals("digest"))completion.put("facts_sha256","0".repeat(64));
            if(name.equals("length"))completion.put("facts_bytes",original.length+1);
            if(name.equals("counts")){((ObjectNode)completion.get("record_counts")).put("file",2);detail="INCOMPLETE: family counts";}
            if(name.equals("changed-stream")){
                byte[] changed=new String(original,StandardCharsets.UTF_8).replace("\"name\":\"F\"","\"name\":\"Q\"").getBytes(StandardCharsets.UTF_8);
                check(changed.length==original.length&&!Arrays.equals(changed,original),"same-size changed-stream stimulus");
                int[] opens={0};
                opener=path->{if(++opens[0]!=1)throw new AssertionError("facts reopened");return new java.io.ByteArrayInputStream(changed);};
            }
            if(name.equals("read-failure")){opener=path->new java.io.InputStream(){public int read()throws java.io.IOException{throw new java.io.IOException("injected facts read failure");}};type=java.io.IOException.class;detail="injected facts read failure";}
            if(name.equals("close-failure")){opener=path->new java.io.ByteArrayInputStream(original){public void close()throws java.io.IOException{throw new java.io.IOException("injected facts close failure");}};type=java.io.IOException.class;detail="injected facts close failure";}
            Files.write(source.resolve("facts.ndjson"),content);
            Files.write(source.resolve("complete.json"),bytes(completion));
            final Assembler.FactsOpener selected=opener;
            expectReject(name,type,detail,()->new Assembler().assemble(source,output,REV,selected));
            check(!Files.exists(output.resolve("complete.json")),name+" publishes no completion");
        }
        byte[] nativeBytes=Files.readAllBytes(work.resolve("native-a/native.json"));
        JsonNode validation=Validator.report(nativeBytes,f.input());
        JsonNode complete=read(work.resolve("native-a/complete.json"));
        check(str(validation,"native_sha256").equals(Hashing.sha256Hex(nativeBytes))&&validation.get("native_sha256").equals(complete.get("native_sha256")),"validated snapshot digest reused by completion");
        byte[] changed=new String(nativeBytes,StandardCharsets.UTF_8).replace(REV,"0".repeat(64)).getBytes(StandardCharsets.UTF_8);
        JsonNode changedReport=Validator.report(changed,f.input());
        check(changed.length==nativeBytes.length&&!Arrays.equals(changed,nativeBytes)&&str(changedReport,"native_sha256").equals(Hashing.sha256Hex(changed))&&!changedReport.get("native_sha256").equals(validation.get("native_sha256")),"changed native snapshot cannot reuse prior digest");
    }
    private static void dependencyCases(JsonNode root,JsonNode input){
        JsonNode in=input.deepCopy(), mutant=root.deepCopy();
        ((ObjectNode)in).set("dependencies",MAPPER.valueToTree(List.of(
            obj("module_path","m","version","v1","input_sha256","1".repeat(64),"origin","MODULE_CACHE"),
            obj("module_path","n","version","v2","input_sha256","2".repeat(64),"origin","MODULE_CACHE"))));
        ObjectNode target=obj("scope","EXTERNAL","module_path","m","version","v1","dependency_input_sha256","1".repeat(64),"package_path","m/store","object_kind","FUNCTION","name","Save","locator",obj("status","EXACT","form","PACKAGE_OBJECT","name","Save"));
        ((ObjectNode)occurrence(mutant).get("data").get("binding")).set("target",target);
        valid(mutant,in,"dependency exact tuple control");
        target.put("version","v2");invalid(mutant,in,"dependency crossed tuple","REFERENCE","unbound dependency");
        target.put("version","v1").put("dependency_input_sha256","2".repeat(64));invalid(mutant,in,"dependency mismatching digest","REFERENCE","unbound dependency");
        target.put("dependency_input_sha256","1".repeat(64)).put("module_path","absent");invalid(mutant,in,"dependency unknown module","REFERENCE","unbound dependency");
    }
    public static void main(String[] args)throws Exception{
        CanonicalSelfTest.run();
        Path work=Path.of(args[0]).toAbsolutePath();Files.createDirectories(work);
        SemanticKey vector=new SemanticKey("go-id-v1",IdentityKind.FILE,Map.of("context","0".repeat(64),"path","é.go"));
        check(new IdentityService().idFor(vector).value().equals("go-file:4f308eac231c7d992bfafb9dd79eb55ad36d78aae6d729eecd729d1cd26f3a8b"),"literal identity vector");
        check(token(obj("b",2,"a",1)).equals("{\"a\":1,\"b\":2}"),"literal JSON encoding");
        check(token(obj("\ue000",1,"\ud800\udc00",2)).startsWith("{\"\ud800\udc00\""),"UTF-16 JSON order");check(M2mCanonical.utf8Order().compare("\ue000","\ud800\udc00")<0,"unsigned UTF-8 record order");
        expectReject("duplicate JSON field",com.fasterxml.jackson.core.JsonParseException.class,"Duplicate field",()->read("{\"a\":1,\"a\":2}".getBytes(StandardCharsets.UTF_8)));
        expectReject("trailing JSON",com.fasterxml.jackson.databind.exc.MismatchedInputException.class,"Trailing token",()->read("{} {}".getBytes(StandardCharsets.UTF_8)));
        expectReject("null",IllegalArgumentException.class,"Semantic JSON cannot contain null",()->read("{\"a\":null}".getBytes(StandardCharsets.UTF_8)));
        expectReject("float",IllegalArgumentException.class,"Unsupported semantic JSON value",()->read("{\"a\":1.5}".getBytes(StandardCharsets.UTF_8)));
        expectReject("unsafe integer",IllegalArgumentException.class,"Integer exceeds RFC 8785 safe range",()->read("{\"a\":9007199254740992}".getBytes(StandardCharsets.UTF_8)));
        expectReject("unpaired surrogate",IllegalArgumentException.class,"Unpaired high surrogate",()->bytes(obj("s","\ud800")));
        Fixture f=fixture();transport(work.resolve("facts-a"),f);new Assembler().assemble(work.resolve("facts-a"),work.resolve("native-a"),REV);Assembler.validateBundle(work.resolve("native-a"));checks++;System.out.println("PASS actual Java serialization/validation/completion");
        transport(work.resolve("facts-b"),f);new Assembler().assemble(work.resolve("facts-b"),work.resolve("native-b"),REV);
        for(String name:List.of("input.json","native.json","validation.json","complete.json"))check(Arrays.equals(Files.readAllBytes(work.resolve("native-a").resolve(name)),Files.readAllBytes(work.resolve("native-b").resolve(name))),"deterministic "+name);
        expectReject("existing destination",IllegalArgumentException.class,"INCOMPLETE: destination already exists",()->new Assembler().assemble(work.resolve("facts-a"),work.resolve("native-a"),REV));
        Fixture dup=fixture();dup.facts().add(dup.facts().get(0));transport(work.resolve("duplicate"),dup);expectReject("duplicate logical key",IllegalArgumentException.class,"DUPLICATE: logical key",()->new Assembler().assemble(work.resolve("duplicate"),work.resolve("bad-duplicate"),REV));
        transport(work.resolve("truncated"),f);Path fp=work.resolve("truncated/facts.ndjson");byte[] fb=Files.readAllBytes(fp);Files.write(fp,Arrays.copyOf(fb,fb.length-1));expectReject("truncated facts",IllegalArgumentException.class,"INCOMPLETE: final NDJSON LF",()->new Assembler().assemble(work.resolve("truncated"),work.resolve("bad-truncated"),REV));
        check(!Files.exists(work.resolve("bad-truncated/complete.json")),"missing final LF publishes no completion");
        transportCases(work,f);
        JsonNode root=read(work.resolve("native-a/native.json"));
        dependencyCases(root,f.input());
        JsonNode neutral=root.deepCopy();ObjectNode neutralRow=occurrence(neutral),nd=(ObjectNode)neutralRow.get("data");nd.put("kind","UNCLASSIFIED_APPLICATION");nd.put("classification_basis","UNAVAILABLE_TYPE_INFORMATION");nd.remove(List.of("binding","dispatch","call_mode"));String diagId="";for(JsonNode row:neutral.get("records"))if(str(row,"family").equals("diagnostic"))diagId=str(row,"id");nd.set("diagnostic_refs",MAPPER.valueToTree(List.of(obj("scope","LOCAL","id",diagId))));((ObjectNode)neutralRow.get("key").get("ingredients")).put("occurrence_kind","UNCLASSIFIED_APPLICATION");reidentify(neutralRow);valid(neutral,f.input(),"C1 neutral application with diagnostic");
        nd.set("binding",occurrence(root).get("data").get("binding"));invalid(neutral,f.input(),"C1 neutral application forbids binding","SHAPE","unknown field binding");nd.remove("binding");nd.set("diagnostic_refs",array());invalid(neutral,f.input(),"C1 neutral application requires diagnostic","SEMANTIC_STATE","unavailable evidence requires diagnostic");
        JsonNode mutant=root.deepCopy();((ObjectNode)occurrence(mutant).get("data").get("binding").get("target")).put("id","go-decl:"+"f".repeat(64));invalid(mutant,f.input(),"dangling target","REFERENCE","dangling ID go-decl:");
        mutant=root.deepCopy();((ObjectNode)named(mutant,"F").get("data")).set("owner",obj("scope","LOCAL","id",str(named(mutant,"G"),"id")));invalid(mutant,f.input(),"wrong owner","OWNER","package declaration owner");
        mutant=root.deepCopy();((ObjectNode)occurrence(mutant).get("data")).put("invented",true);invalid(mutant,f.input(),"unknown data field","SHAPE","unknown field invented");
        mutant=root.deepCopy();((ObjectNode)mutant.get("analysis")).put("semantic_status","COMPLETE");invalid(mutant,f.input(),"false semantic COMPLETE","SEMANTIC_STATE","COMPLETE");
        mutant=root.deepCopy();((ObjectNode)occurrence(mutant).get("data").get("dispatch")).put("kind","INTERFACE").put("status","UNKNOWN");invalid(mutant,f.input(),"direct target mislabeled interface","SEMANTIC_STATE","interface declaration dispatch");
        mutant=root.deepCopy();((ObjectNode)occurrence(mutant).get("data").get("binding")).set("target",obj("scope","PREDECLARED","object_kind","INTERFACE_METHOD","name","Error","locator",obj("status","EXACT","form","NAMED_MEMBER","owner","error","member_kind","INTERFACE_METHOD","member","Error")));((ObjectNode)occurrence(mutant).get("data").get("dispatch")).put("kind","INTERFACE").put("status","UNKNOWN");valid(mutant,f.input(),"predeclared error.Error interface binding");
        ((ObjectNode)occurrence(mutant).get("data").get("binding").get("target").get("locator")).put("owner","invented");invalid(mutant,f.input(),"illegal predeclared member","REFERENCE","predeclared member");
        mutant=root.deepCopy();((ObjectNode)occurrence(mutant).get("data").get("binding")).set("target",obj("scope","OUT_OF_SCOPE","module_root",".","package_path","example.invalid/test/store","object_kind","METHOD","name","Save","reason","UNSELECTED_PACKAGE","locator",obj("status","EXACT","form","NAMED_MEMBER","owner","A","member_kind","METHOD","member","Save")));valid(mutant,f.input(),"C2 exact named member envelope");
        ((ObjectNode)occurrence(mutant).get("data").get("binding").get("target").get("locator")).put("member","Wrong");invalid(mutant,f.input(),"C2 member name mismatch","REFERENCE","member name");
        mutant=root.deepCopy();JsonNode limited=obj("scope","OUT_OF_SCOPE","module_root",".","package_path","example.invalid/test/store","object_kind","METHOD","name","Save","reason","UNSELECTED_PACKAGE","locator",obj("status","LIMITED","reason","DECLARING_OWNER_UNAVAILABLE","diagnostic_refs",List.of(obj("scope","LOCAL","id",diagId))));((ObjectNode)occurrence(mutant).get("data").get("binding")).set("target",limited);valid(mutant,f.input(),"C2 limited known-callable target retains boundary evidence");((ObjectNode)limited.get("locator")).set("diagnostic_refs",array());invalid(mutant,f.input(),"C2 limited target requires diagnostic","SEMANTIC_STATE","unavailable evidence requires diagnostic");
        byte[] truncated=Arrays.copyOf(Files.readAllBytes(work.resolve("native-a/native.json")),20);invalidReport(Validator.report(truncated,f.input()),"truncated native bytes","SHAPE","end-of-input");
        System.out.println("PASS "+checks+" focused checks; synthetic Java transport only, not Go execution");
    }
}
