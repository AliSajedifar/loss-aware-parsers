package org.mono2micro.goparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.mono2micro.parser.contract.Hashing;
import org.mono2micro.parser.identity.*;
import static org.mono2micro.goparser.Json.*;

/** Native checks operate on parsed serialized bytes and the separately bound input inventory. */
public final class Validator {
    private static final Set<String> CALLABLE=Set.of("FUNCTION","METHOD","INTERFACE_METHOD","INIT_FUNCTION","CLOSURE");
    private static final Set<String> TYPES=Set.of("DEFINED_TYPE","ALIAS","ANONYMOUS_TYPE");
    private static final Set<String> CATEGORIES=Set.of("DECLARATION","CALL_EXPR","ACCESS","TYPE_USE","IDENTIFIER","COMMENT","TAG","IMPORT");
    private final Map<String,JsonNode> index=new HashMap<>();
    private final Map<String,byte[]> sources=new HashMap<>();
    private final Map<String,JsonNode> inventory=new HashMap<>();
    private final Map<String,List<JsonNode>> fileRecords=new HashMap<>();
    private record DependencyTuple(JsonNode module,JsonNode version,JsonNode digest) {}
    private final Set<DependencyTuple> dependencies=new HashSet<>();
    private JsonNode input;
    private boolean loss;

    public static JsonNode report(byte[] bytes,JsonNode input){
        try{return reportParsed(bytes,read(bytes),input);}catch(Exception e){return failedReport(bytes,e);}
    }
    private static JsonNode failedReport(byte[] bytes,Exception error){
        String detail=Objects.toString(error.getMessage(),error.getClass().getSimpleName());
        return obj("version","go-native-validation-v1","native_sha256",Hashing.sha256Hex(bytes),"status","INVALID","errors",List.of(obj("code","SHAPE","detail",detail)));
    }
    // The caller has just parsed this exact immutable byte snapshot with Json.read.
    // Reuse its tree; all identity, shape, source, ownership and coverage checks run.
    static JsonNode reportParsed(byte[] bytes,JsonNode parsed,JsonNode input){
        ArrayNode errors=array();
        try{new Validator().validate(parsed,input);}catch(Exception e){String detail=Objects.toString(e.getMessage(),e.getClass().getSimpleName());String code=detail.contains(":")?detail.substring(0,detail.indexOf(':')):"SHAPE";if(!Set.of("SHAPE","DUPLICATE","IDENTITY","REFERENCE","OWNER","SOURCE","SEMANTIC_STATE","INVENTORY","INCOMPLETE").contains(code))code="SHAPE";errors.add(obj("code",code,"detail",detail));}
        return obj("version","go-native-validation-v1","native_sha256",Hashing.sha256Hex(bytes),"status",errors.isEmpty()?"VALID":"INVALID","errors",errors);
    }
    static void input(JsonNode n){
        shape(n,"format_version repository module build extractor scope files dependencies","");require(str(n,"format_version").equals("go-facts-v1"),"SHAPE","input version");
        shape(n.get("repository"),"identity revision tree_sha256","");shape(n.get("module"),"root path go_directive","");
        shape(n.get("build"),"go_version go_binary_sha256 x_tools_version goos goarch tags cgo_enabled tests go_work dependency_mode compiler","");
        JsonNode b=n.get("build");require(b.get("tests").isBoolean()&&!b.get("tests").booleanValue()&&b.get("cgo_enabled").isBoolean(),"SHAPE","build booleans");
        require(b.get("tags").isArray(),"SHAPE","build tags");oneOf(str(b,"dependency_mode"),"MOD_READONLY|VENDOR");
        JsonNode compiler=b.get("compiler");if(b.get("cgo_enabled").booleanValue()){shape(compiler,"status identity target inputs_sha256","");require(str(compiler,"status").equals("BOUND"),"SHAPE","compiler binding");}else{shape(compiler,"status","");require(str(compiler,"status").equals("NOT_USED"),"SHAPE","compiler unused");}
        shape(n.get("extractor"),"revision configuration_sha256 meaning_version","");require(str(n.get("extractor"),"meaning_version").equals("go-extraction-v1"),"SHAPE","meaning version");
        shape(n.get("scope"),"policy overrides","");require(str(n.get("scope"),"policy").equals("go-production-authored-files-v1")&&n.get("scope").get("overrides").isArray(),"SHAPE","scope");
        for(JsonNode o:n.get("scope").get("overrides")){shape(o,"path role reason","");path(str(o,"path"));}
        require(n.get("files").isArray()&&n.get("dependencies").isArray(),"SHAPE","input arrays");
        Set<String> paths=new HashSet<>();String previous=null;
        for(JsonNode f:n.get("files")){shape(f,"path sha256 byte_length entry_kind","");String p=str(f,"path");path(p);require(paths.add(p.toLowerCase(Locale.ROOT)),"INVENTORY","case-colliding path");require(hash(str(f,"sha256"))&&number(f,"byte_length")>=0,"SOURCE","inventory hash/length");oneOf(str(f,"entry_kind"),"REGULAR|SYMLINK");if(previous!=null)require(org.mono2micro.parser.contract.M2mCanonical.utf8Order().compare(previous,p)<0,"INVENTORY","file order");previous=p;}
        for(JsonNode d:n.get("dependencies")){shape(d,"module_path version input_sha256 origin","replace_path replace_input_sha256");oneOf(str(d,"origin"),"MODULE_CACHE|VENDOR|LOCAL_REPLACE|STANDARD_LIBRARY");require(hash(str(d,"input_sha256")),"SHAPE","dependency hash");if(str(d,"origin").equals("LOCAL_REPLACE"))require(d.has("replace_path")&&d.has("replace_input_sha256"),"SHAPE","replacement binding");}
    }
    private void validate(JsonNode root,JsonNode in){
        input(in);input=in;
        for(JsonNode d:in.get("dependencies"))dependencies.add(new DependencyTuple(d.get("module_path"),d.get("version"),d.get("input_sha256")));
        shape(root,"contract_version identity_version analysis records","");require(str(root,"contract_version").equals("go-native-v1")&&str(root,"identity_version").equals("go-id-v1"),"SHAPE","native versions");
        JsonNode analysis=root.get("analysis");shape(analysis,"input_sha256 facts_sha256 assembler_revision assembler_config_sha256 semantic_status limitations","");String context=str(analysis,"input_sha256");require(hash(context)&&hash(str(analysis,"facts_sha256"))&&hash(str(analysis,"assembler_config_sha256")),"SHAPE","analysis hashes");oneOf(str(analysis,"semantic_status"),"COMPLETE|PARTIAL");require(analysis.get("limitations").isArray(),"SHAPE","limitations");
        String priorLimit="";for(JsonNode l:analysis.get("limitations")){oneOf(l.asText(),"PRODUCTION_CONTEXT_ONLY|DEPENDENCY_BODIES_NOT_EXTRACTED|NO_POINTS_TO|NO_REFLECTION_TARGETS|CANDIDATES_DISABLED|BOUNDED_CANDIDATE_UNIVERSE|PARTIAL_SEMANTICS|UNMAPPED_COMPILER_SOURCE");require(priorLimit.compareTo(l.asText())<0,"SHAPE","sorted limitation set");priorLimit=l.asText();}
        require(root.get("records").isArray(),"SHAPE","records array");
        Set<String> semanticKeys=new HashSet<>();String previousFamily="",previousKey="";
        for(JsonNode r:root.get("records")){
            shape(r,"family id semantic_key key data","");NativeKeys.family(r);String id=str(r,"id");require(index.putIfAbsent(id,r)==null,"DUPLICATE","record ID");
            SemanticKey sk=NativeKeys.semantic(r.get("key"),context,v->str(v,"id"),true);
            require(new IdentityService().idFor(sk).value().equals(id)&&str(r,"semantic_key").equals(sk.canonicalString()),"IDENTITY","ID/canonical key disagreement");require(semanticKeys.add(sk.canonicalString()),"DUPLICATE","semantic key");
            String f=str(r,"family"),k=str(r,"semantic_key");require(f.compareTo(previousFamily)>0||f.equals(previousFamily)&&org.mono2micro.parser.contract.M2mCanonical.utf8Order().compare(previousKey,k)<0,"IDENTITY","record sort order");previousFamily=f;previousKey=k;
        }
        for(JsonNode f:in.get("files"))inventory.put(str(f,"path"),f);
        for(JsonNode r:index.values())if(str(r,"family").equals("file"))file(r);
        require(sources.size()<=inventory.size(),"INVENTORY","source inventory");
        Set<String> represented=new HashSet<>();for(JsonNode r:index.values())if(str(r,"family").equals("file"))require(represented.add(str(r.get("data"),"path")),"DUPLICATE","file path");require(represented.equals(inventory.keySet()),"INVENTORY","missing inventoried file record");
        for(JsonNode r:index.values()){
            JsonNode d=r.get("data"),ki=r.get("key").get("ingredients");
            ki.fields().forEachRemaining(e->{if(e.getValue().isObject()){JsonNode target=get(str(e.getValue(),"id"));String name=e.getKey();if(name.equals("file"))require(str(target,"family").equals("file"),"REFERENCE","key file kind");if(name.equals("anchor"))require(Set.of("file","package").contains(str(target,"family")),"REFERENCE","diagnostic anchor kind");}});
            refs(d);
            switch(str(r,"family")){
                case "package" -> {shape(d,"import_path name module_root status diagnostic_refs","");oneOf(str(d,"status"),"COMPLETE|PARTIAL|UNAVAILABLE");equal(ki.get("import_path"),d.get("import_path"),"IDENTITY","package path");diagnostics(d);if(!str(d,"status").equals("COMPLETE")){unavailable(d);boolean required=false;for(JsonNode v:d.get("diagnostic_refs"))required|=local(v,"diagnostic").get("data").path("affects_required_semantics").asBoolean();require(required,"SEMANTIC_STATE","partial package requires required-loss diagnostic");}}
                case "file" -> {}
                case "declaration" -> declaration(r);
                case "occurrence" -> occurrence(r);
                case "diagnostic" -> {shape(d,"code severity stage anchor related_refs affects_required_semantics","span");oneOf(str(d,"code"),"LIST_ERROR|PARSE_ERROR|TYPE_ERROR|DEPENDENCY_ERROR|SOURCE_UNAVAILABLE|BINDING_UNAVAILABLE|UNSUPPORTED_NATIVE_FACT|UNMAPPED_COMPILER_SOURCE|CANDIDATE_UNIVERSE_LIMITED");oneOf(str(d,"stage"),"INVENTORY|LOAD|PARSE|TYPE|EXTRACT");oneOf(str(d,"severity"),"INFO|WARNING|ERROR");require(d.get("affects_required_semantics").isBoolean(),"SHAPE","effect flag");loss|=d.get("affects_required_semantics").booleanValue();equal(ki.get("code"),d.get("code"),"IDENTITY","diagnostic code");equal(ki.get("anchor").get("id"),d.get("anchor").get("id"),"IDENTITY","diagnostic anchor");if(d.has("span"))span(d.get("span"),false);}
                case "relation" -> relation(r);
            }
        }
        for(JsonNode r:index.values())if(r.get("data").has("owner"))owner(r,new HashSet<>());
        initializerGroups();
        for(JsonNode r:index.values()){
            JsonNode file=r.get("data").get("file");
            if(file!=null)fileRecords.computeIfAbsent(str(file,"id"),k->new ArrayList<>()).add(r);
        }
        for(JsonNode r:index.values())if(str(r,"family").equals("file"))reconcile(r);
        require(!loss||str(analysis,"semantic_status").equals("PARTIAL"),"SEMANTIC_STATE","lost static evidence cannot be COMPLETE");
    }
    private JsonNode get(String id){JsonNode r=index.get(id);require(r!=null,"REFERENCE","dangling ID "+id);return r;}
    private JsonNode local(JsonNode ref,String family){shape(ref,"scope id","");require(str(ref,"scope").equals("LOCAL"),"REFERENCE","LOCAL required");JsonNode r=get(str(ref,"id"));require(family.isEmpty()||str(r,"family").equals(family),"REFERENCE","target family "+family);return r;}
    private void diagnostics(JsonNode d){require(d.get("diagnostic_refs").isArray(),"SHAPE","diagnostic refs");Set<String> seen=new HashSet<>();for(JsonNode v:d.get("diagnostic_refs")){local(v,"diagnostic");require(seen.add(str(v,"id")),"DUPLICATE","diagnostic_refs ID");}}
    private void unavailable(JsonNode d){require(d.has("diagnostic_refs")&&!d.get("diagnostic_refs").isEmpty(),"SEMANTIC_STATE","unavailable evidence requires diagnostic");loss=true;}
    private void file(JsonNode r){
        JsonNode d=r.get("data");shape(d,"path sha256 byte_length role membership semantic_inclusion origin parse_status diagnostic_refs inventory","package content_base64 generated_evidence");String p=str(d,"path");path(p);JsonNode f=inventory.get(p);require(f!=null,"INVENTORY","file not inventoried");equal(d.get("sha256"),f.get("sha256"),"SOURCE","file digest binding");equal(d.get("byte_length"),f.get("byte_length"),"SOURCE","file length binding");equal(r.get("key").get("ingredients").get("path"),d.get("path"),"IDENTITY","file key path");
        oneOf(str(d,"membership"),"ACTIVE|INACTIVE_BUILD|EXCLUDED_TEST|NON_GO|UNAVAILABLE");oneOf(str(d,"role"),"PRODUCTION|TEST|TOOL|EXAMPLE|MAINTENANCE|TEMPLATE|ASSET|CONFIG|UNKNOWN");oneOf(str(d,"semantic_inclusion"),"SELECTED|INVENTORY_ONLY");oneOf(str(d,"origin"),"AUTHORED|GENERATED|UNKNOWN");oneOf(str(d,"parse_status"),"OK|ERROR|NOT_ATTEMPTED");diagnostics(d);
        if(str(d,"semantic_inclusion").equals("SELECTED")){require(d.has("content_base64")&&d.has("package"),"SOURCE","selected source bytes/package");local(d.get("package"),"package");require(Set.of("ACTIVE","UNAVAILABLE").contains(str(d,"membership")),"INVENTORY","selected file cannot be inactive");if(!str(d,"parse_status").equals("OK")){unavailable(d);}}
        if(d.has("content_base64")){byte[] content=Base64.getDecoder().decode(str(d,"content_base64"));require(content.length==number(d,"byte_length")&&Hashing.sha256Hex(content).equals(str(d,"sha256")),"SOURCE","source bytes");sources.put(str(r,"id"),content);}
        if(str(d,"origin").equals("GENERATED")){require(d.has("generated_evidence"),"SOURCE","generated evidence");shape(d.get("generated_evidence"),"kind reason","span");oneOf(str(d.get("generated_evidence"),"kind"),"STANDARD_HEADER|SOURCE_POLICY");}
    }
    static void path(String p){require(!p.isEmpty()&&!p.startsWith("/")&&!p.contains("\\")&&!p.contains(":"),"SOURCE","relative path");for(String s:p.split("/",-1))require(!s.isEmpty()&&!s.equals(".")&&!s.equals(".."),"SOURCE","path segment");}
    private void span(JsonNode s,boolean nonempty){shape(s,"file start end","");JsonNode file=local(s.get("file"),"file");long a=number(s,"start"),b=number(s,"end");require(a>=0&&b>=a&&(!nonempty||b>a)&&b<=number(file.get("data"),"byte_length"),"SOURCE","span bounds");require(sources.containsKey(str(file,"id")),"SOURCE","span has no bound original bytes");}
    private void common(JsonNode r){JsonNode d=r.get("data"),ki=r.get("key").get("ingredients");diagnostics(d);span(d.get("span"),true);local(d.get("file"),"file");equal(d.get("span").get("file"),d.get("file"),"SOURCE","span file");equal(ki.get("file").get("id"),d.get("file").get("id"),"IDENTITY","key file");equal(ki.get("start"),d.get("span").get("start"),"IDENTITY","key start");equal(ki.get("end"),d.get("span").get("end"),"IDENTITY","key end");String name=str(r,"family").equals("declaration")?"declaration_kind":"occurrence_kind";equal(ki.get(name),d.get("kind"),"IDENTITY","key discriminator");local(d.get("owner"),"");}
    private void declaration(JsonNode r){
        JsonNode d=r.get("data");String kind=str(d,"kind");oneOf(kind,"DEFINED_TYPE|ALIAS|ANONYMOUS_TYPE|FUNCTION|METHOD|INTERFACE_METHOD|INIT_FUNCTION|CLOSURE|INITIALIZER|FIELD|GLOBAL_VAR|GLOBAL_CONST|PARAMETER|RESULT|TYPE_PARAMETER|LOCAL_BINDING|BLANK_BINDING");
        String base="kind display_name owner file span origin diagnostic_refs type_status";String optional="name name_span tag_refs comment_refs";
        oneOf(str(d,"origin"),"AUTHORED|GENERATED|UNKNOWN");
        if(d.has("tag_refs")){
            require(d.get("tag_refs").isArray(),"SHAPE","tag_refs array");
            for(JsonNode ref:d.get("tag_refs")){
                JsonNode tag=local(ref,"occurrence").get("data");
                require(str(tag,"kind").equals("TAG"),"REFERENCE","tag_refs TAG kind");
                require(kind.equals("FIELD"),"REFERENCE","tag_refs FIELD association");
                equal(tag.get("target"),obj("scope","LOCAL","id",str(r,"id")),"REFERENCE","tag_refs target backlink");
            }
        }
        if(CALLABLE.contains(kind)){
            shape(d,base+" written_signature_status signature_status parameters results type_parameters body_state",optional+" written_signature signature receiver");require(str(d,"type_status").equals("NOT_APPLICABLE"),"SEMANTIC_STATE","callable type");knownText(d,"written_signature_status","written_signature");knownText(d,"signature_status","signature");oneOf(str(d,"body_state"),"SOURCE_BODY|NO_BODY|UNAVAILABLE");if(str(d,"body_state").equals("UNAVAILABLE"))unavailable(d);
            declarationArray(d,"parameters",Set.of("PARAMETER"));declarationArray(d,"results",Set.of("RESULT"));declarationArray(d,"type_parameters",Set.of("TYPE_PARAMETER"));
            if(kind.equals("METHOD")){require(d.has("receiver"),"OWNER","method receiver");JsonNode recv=d.get("receiver");shape(recv,"type form parameter","");oneOf(str(recv,"form"),"VALUE|POINTER");JsonNode param=local(recv.get("parameter"),"declaration");require(str(param.get("data"),"kind").equals("PARAMETER"),"OWNER","receiver parameter kind");equal(param.get("data").get("owner").get("id"),r.get("id"),"OWNER","receiver parameter owner");if(str(recv.get("type"),"scope").equals("LOCAL"))equal(recv.get("type"),d.get("owner"),"OWNER","receiver/type owner");}else require(!d.has("receiver"),"SHAPE","receiver on nonmethod");
        }else if(kind.equals("INITIALIZER")){
            shape(d,base+" value_spec_span rhs_index initializes_status initializer_order_status",optional+" initializes lhs_candidates initializer_order");require(str(d,"type_status").equals("NOT_APPLICABLE"),"SEMANTIC_STATE","initializer type");span(d.get("value_spec_span"),true);JsonNode v=d.get("value_spec_span"),s=d.get("span");equal(v.get("file"),s.get("file"),"SOURCE","initializer file");require(number(v,"start")<=number(s,"start")&&number(v,"end")>=number(s,"end")&&number(d,"rhs_index")>=0,"SOURCE","initializer RHS region");
            oneOf(str(d,"initializes_status"),"KNOWN|UNAVAILABLE");boolean known=str(d,"initializes_status").equals("KNOWN");String field=known?"initializes":"lhs_candidates";require(d.has(field)&&!d.get(field).isEmpty()&&!d.has(known?"lhs_candidates":"initializes"),"SEMANTIC_STATE","initializer LHS state");declarationArray(d,field,Set.of("GLOBAL_VAR","BLANK_BINDING"));if(!known)unavailable(d);
            oneOf(str(d,"initializer_order_status"),"KNOWN|UNAVAILABLE");if(str(d,"initializer_order_status").equals("KNOWN"))require(known&&number(d,"initializer_order")>=0,"SEMANTIC_STATE","initializer ordinal");else{require(!d.has("initializer_order"),"SEMANTIC_STATE","unavailable ordinal");unavailable(d);}
        }else{
            shape(d,base+" type_origin type_use_refs",optional+" type_text inferred_type_text type_parameters alias_target");oneOf(str(d,"type_status"),"KNOWN|UNAVAILABLE");oneOf(str(d,"type_origin"),"WRITTEN|INFERRED|UNAVAILABLE");String origin=str(d,"type_origin");boolean known=str(d,"type_status").equals("KNOWN");if(!known)unavailable(d);
            if(origin.equals("WRITTEN")){require(!str(d,"type_text").isEmpty()&&!d.has("inferred_type_text"),"SEMANTIC_STATE","written type");}else if(origin.equals("INFERRED")&&known){require(!str(d,"inferred_type_text").isEmpty()&&!d.has("type_text"),"SEMANTIC_STATE","inferred type");}else require(!known&&!d.has("type_text")&&!d.has("inferred_type_text"),"SEMANTIC_STATE","unavailable type text");
            require(d.get("type_use_refs").isArray(),"SHAPE","type use refs");for(JsonNode t:d.get("type_use_refs"))require(str(local(t,"occurrence").get("data"),"kind").equals("TYPE_USE"),"REFERENCE","type-use kind");if(TYPES.contains(kind))declarationArray(d,"type_parameters",Set.of("TYPE_PARAMETER"));else require(!d.has("type_parameters")&&!d.has("alias_target"),"SHAPE","type-only fields");if(!kind.equals("ALIAS"))require(!d.has("alias_target"),"SHAPE","alias target");
        }
        common(r);if(d.has("name")){require(d.has("name_span"),"SOURCE","name span");span(d.get("name_span"),true);require(slice(d.get("name_span")).equals(str(d,"name")),"SOURCE","written declaration name");}
    }
    private void knownText(JsonNode d,String status,String field){oneOf(str(d,status),"KNOWN|UNAVAILABLE");if(str(d,status).equals("KNOWN"))require(!str(d,field).isEmpty(),"SEMANTIC_STATE","known text");else{require(!d.has(field),"SEMANTIC_STATE","unavailable text present");unavailable(d);}}
    private void declarationArray(JsonNode d,String name,Set<String> kinds){require(d.has(name)&&d.get(name).isArray(),"SHAPE","ordered "+name);Set<String> unique=new HashSet<>();for(JsonNode v:d.get(name)){JsonNode target=local(v,"declaration");require(kinds.contains(str(target.get("data"),"kind"))&&unique.add(str(target,"id")),"REFERENCE","declaration array kind/duplicate");}}
    private String slice(JsonNode span){byte[] b=sources.get(str(span.get("file"),"id"));return new String(Arrays.copyOfRange(b,(int)number(span,"start"),(int)number(span,"end")),java.nio.charset.StandardCharsets.UTF_8);}
    private void occurrence(JsonNode r){
        JsonNode d=r.get("data");String kind=str(d,"kind"),base="kind file span owner diagnostic_refs";
        switch(kind){
            case "UNCLASSIFIED_APPLICATION"->{shape(d,base+" classification_basis argument_count","");oneOf(str(d,"classification_basis"),"UNAVAILABLE_TYPE_INFORMATION|INVALID_TYPE_INFORMATION");unavailable(d);}
            case "CONVERSION"->{shape(d,base+" classification_basis type_text target argument_count","");require(str(d,"classification_basis").equals("TYPE_EXPRESSION")&&!str(d,"type_text").isEmpty(),"SEMANTIC_STATE","conversion evidence");targetKinds(d.get("target"),Set.of("DEFINED_TYPE","ALIAS","ANONYMOUS_TYPE","TYPE_PARAMETER"));}
            case "CALL"->{shape(d,base+" classification_basis call_mode binding dispatch argument_count","type_argument_texts type_argument_refs selection");oneOf(str(d,"classification_basis"),"CALLABLE_OBJECT|CALLABLE_TYPE|BUILTIN_OBJECT");oneOf(str(d,"call_mode"),"ORDINARY|GO|DEFER");binding(d);if(d.has("selection")){JsonNode s=d.get("selection");shape(s,"declared_method receiver_type_text promotion_path indirect","declared_receiver_form");equal(s.get("declared_method"),d.get("binding").get("target"),"REFERENCE","selection target");indices(s.get("promotion_path"));require(s.get("indirect").isBoolean()&&!str(s,"receiver_type_text").isEmpty(),"SHAPE","selection evidence");if(s.has("declared_receiver_form"))oneOf(str(s,"declared_receiver_form"),"VALUE|POINTER|INTERFACE");}arguments(d);}
            case "ACCESS"->{shape(d,base+" access target","access_path receiver_type_text indirect");oneOf(str(d,"access"),"READ|WRITE|READ_WRITE|ADDRESS");targetKinds(d.get("target"),Set.of("FIELD","GLOBAL_VAR"));if(d.has("access_path"))indices(d.get("access_path"));else unavailable(d);}
            case "TYPE_USE"->{shape(d,base+" role target type_status type_origin","type_text instance_state type_argument_texts type_argument_refs");oneOf(str(d,"role"),"DECLARED|RECEIVER|PARAMETER|RESULT|CONSTRAINT|EMBED|INSTANTIATION|EXPRESSION");oneOf(str(d,"type_status"),"KNOWN|UNAVAILABLE");oneOf(str(d,"type_origin"),"WRITTEN|INFERRED");if(str(d,"type_origin").equals("WRITTEN")||str(d,"type_status").equals("KNOWN"))require(!str(d,"type_text").isEmpty(),"SEMANTIC_STATE","type-use text");else require(!d.has("type_text"),"SEMANTIC_STATE","unavailable inferred type text");if(str(d,"type_status").equals("UNAVAILABLE"))unavailable(d);targetKinds(d.get("target"),Set.of("DEFINED_TYPE","ALIAS","ANONYMOUS_TYPE","TYPE_PARAMETER"));if(d.has("instance_state"))oneOf(str(d,"instance_state"),"CONCRETE|OPEN|INVALID");arguments(d);}
            case "IDENTIFIER"->{shape(d,base+" source_text role","binding");oneOf(str(d,"role"),"DECLARATION|USE|PACKAGE|LABEL");require(!str(d,"source_text").equals("_"),"SHAPE","blank identifier occurrence");}
            case "COMMENT"->{shape(d,base+" source_text attachment","target");oneOf(str(d,"attachment"),"DOC|TRAILING|FILE|UNATTACHED");}
            case "TAG"->{shape(d,base+" source_text target","");targetKinds(d.get("target"),Set.of("FIELD"));}
            case "IMPORT"->{shape(d,base+" import_path target import_kind","name");oneOf(str(d,"import_kind"),"NAMED|DEFAULT|BLANK|DOT");if(str(d.get("target"),"scope").equals("LOCAL"))local(d.get("target"),"package");}
            default->throw new IllegalArgumentException("SHAPE: occurrence kind "+kind);
        }
        common(r);if(d.has("argument_count"))require(number(d,"argument_count")>=0,"SHAPE","argument count");if(d.has("source_text"))require(slice(d.get("span")).equals(str(d,"source_text")),"SOURCE","source token text");
    }
    private void indices(JsonNode n){require(n!=null&&n.isArray(),"SHAPE","ordered indices");for(JsonNode v:n)require(v.isIntegralNumber()&&v.longValue()>=0,"SHAPE","index");}
    private void arguments(JsonNode d){
        boolean present=d.has("type_argument_texts"),call=str(d,"kind").equals("CALL");
        require(present==d.has("type_argument_refs"),"SEMANTIC_STATE","paired type arguments");
        if(present){
            JsonNode t=d.get("type_argument_texts"),r=d.get("type_argument_refs");
            require(t.isArray()&&r.isArray()&&t.size()==r.size()&&!t.isEmpty(),"SEMANTIC_STATE","type arguments length");
            for(JsonNode v:t)require(v.isTextual()&&!v.textValue().isEmpty(),"SHAPE","type argument text");
            for(JsonNode v:r){require(v.isArray(),"SHAPE","type argument refs");for(JsonNode element:v)reference(element);}
        }
        JsonNode target=call?d.get("binding").get("target"):d.get("target");
        int arity=genericArity(target,call,new HashSet<>());
        if(call&&str(d.get("binding"),"status").equals("BUILTIN"))arity=0;
        if(arity==0)require(!present&&!d.has("instance_state"),"SEMANTIC_STATE","nongeneric form forbids type arguments/instance state");
        if(present&&arity>0)require(d.get("type_argument_texts").size()==arity,"SEMANTIC_STATE","established generic arity");
        // A generic receiver's type parameters are not callable type parameters.
        // A bare generic TYPE_USE target does not itself prove instantiation.
        boolean established=call?arity>0:d.has("instance_state");
        if(established&&!present)unavailable(d);
        if(!call&&present)require(d.has("instance_state"),"SEMANTIC_STATE","type arguments require instance state");
    }
    // -1 means the serialized evidence does not establish argument arity.
    private int genericArity(JsonNode ref,boolean call,Set<String> seen){
        if(!str(ref,"scope").equals("LOCAL")){
            return !call&&str(ref,"scope").equals("PREDECLARED")?0:-1;
        }
        JsonNode record=local(ref,"declaration"),d=record.get("data");
        require(seen.add(str(record,"id")),"REFERENCE","alias cycle");
        String kind=str(d,"kind");
        if(call){
            if(!d.path("signature_status").asText().equals("KNOWN"))return -1;
            if(kind.equals("METHOD")||kind.equals("INTERFACE_METHOD")){
                // Receiver metadata can describe a generic owner even without
                // callable instantiation arguments at this use site.
                JsonNode owner=d.get("owner");
                int receiver=genericArity(owner,false,new HashSet<>());
                return d.path("type_parameters").isEmpty()&&receiver==0?0:-1;
            }
            return d.get("type_parameters").size();
        }
        if(kind.equals("TYPE_PARAMETER"))return 0;
        if(!TYPES.contains(kind)||!d.path("type_status").asText().equals("KNOWN"))return -1;
        int own=d.get("type_parameters").size();
        if(own>0||!kind.equals("ALIAS"))return own;
        // An alias may fix or transform its target's arguments. Following it
        // proves nongenericity only when the resolved target is nongeneric.
        return d.has("alias_target")&&genericArity(d.get("alias_target"),false,seen)==0?0:-1;
    }
    private void targetKinds(JsonNode ref,Set<String> kinds){if(str(ref,"scope").equals("LOCAL"))require(kinds.contains(str(local(ref,"declaration").get("data"),"kind")),"REFERENCE","local declaration kind");}
    private void binding(JsonNode d){
        JsonNode b=d.get("binding"),p=d.get("dispatch"),t=b.get("target");shape(b,"status target","callee_binding");shape(p,"kind status","");String status=str(b,"status"),kind=str(p,"kind"),dispatch=str(p,"status");oneOf(status,"BOUND|BUILTIN|DYNAMIC|UNRESOLVED");oneOf(kind,"DIRECT|INTERFACE|FUNCTION_VALUE|BUILTIN|REFLECTION|UNDETERMINED");oneOf(dispatch,"STATIC_DECLARATION|UNKNOWN|NOT_APPLICABLE");
        switch(status){
            case "BOUND"->{require(!b.has("callee_binding"),"SEMANTIC_STATE","bound callee binding");require(!str(t,"scope").equals("UNRESOLVED"),"SEMANTIC_STATE","bound unresolved");targetKinds(t,CALLABLE);if(!str(t,"scope").equals("LOCAL"))require(Set.of("FUNCTION","METHOD","INTERFACE_METHOD").contains(str(t,"object_kind")),"SEMANTIC_STATE","boundary callable");require(kind.equals("DIRECT")&&dispatch.equals("STATIC_DECLARATION")||kind.equals("INTERFACE")&&dispatch.equals("UNKNOWN"),"SEMANTIC_STATE","bound dispatch");if(str(t,"scope").equals("LOCAL")){boolean iface=str(local(t,"declaration").get("data"),"kind").equals("INTERFACE_METHOD");require(iface==kind.equals("INTERFACE"),"SEMANTIC_STATE","interface declaration dispatch");}}
            case "BUILTIN"->require(!b.has("callee_binding")&&str(t,"object_kind").equals("BUILTIN")&&kind.equals("BUILTIN")&&dispatch.equals("NOT_APPLICABLE"),"SEMANTIC_STATE","builtin dispatch");
            case "DYNAMIC"->require(str(t,"scope").equals("UNRESOLVED")&&dispatch.equals("UNKNOWN")&&Set.of("FUNCTION_VALUE","REFLECTION").contains(kind),"SEMANTIC_STATE","dynamic dispatch");
            case "UNRESOLVED"->{require(str(t,"scope").equals("UNRESOLVED")&&dispatch.equals("UNKNOWN"),"SEMANTIC_STATE","unresolved dispatch");unavailable(t);}
        }
    }
    private void refs(JsonNode n){
        if(n.isObject()&&n.has("scope")){reference(n);return;}if(n.isContainerNode())n.forEach(this::refs);
    }
    private void reference(JsonNode r){
        String scope=str(r,"scope");
        switch(scope){
            case "LOCAL"->{local(r,"");return;}
            case "UNRESOLVED"->{shape(r,"scope reason diagnostic_refs","");oneOf(str(r,"reason"),"STATIC_BINDING_MISSING|DYNAMIC_FUNCTION_VALUE|REFLECTION|UNSUPPORTED|INVALID_TYPE");diagnostics(r);if(!Set.of("DYNAMIC_FUNCTION_VALUE","REFLECTION").contains(str(r,"reason")))unavailable(r);return;}
            case "EXTERNAL"->{shape(r,"scope module_path version dependency_input_sha256 package_path object_kind locator","name signature display_type");require(dependencies.contains(new DependencyTuple(r.get("module_path"),r.get("version"),r.get("dependency_input_sha256"))),"REFERENCE","unbound dependency");}
            case "OUT_OF_SCOPE"->{shape(r,"scope module_root package_path object_kind locator reason","name path signature display_type");oneOf(str(r,"reason"),"OTHER_MODULE|UNSELECTED_PACKAGE|EXCLUDED_SOURCE");if(r.has("path"))path(str(r,"path"));}
            case "PREDECLARED"->shape(r,"scope object_kind name locator","signature display_type");
            default->throw new IllegalArgumentException("SHAPE: reference scope");
        }
        String kind=str(r,"object_kind");oneOf(kind,"PACKAGE|TYPE|ALIAS|FUNCTION|METHOD|INTERFACE_METHOD|FIELD|VARIABLE|CONSTANT|PARAMETER|RESULT|TYPE_PARAMETER|BUILTIN|NIL|UNKNOWN");JsonNode loc=r.get("locator");String status=str(loc,"status");oneOf(status,"EXACT|LIMITED");
        if(status.equals("LIMITED")){shape(loc,"status reason diagnostic_refs","");require(!scope.equals("PREDECLARED"),"REFERENCE","limited predeclared");oneOf(str(loc,"reason"),"DECLARING_OWNER_UNAVAILABLE|OBJECT_PATH_UNAVAILABLE|OBJECT_KIND_UNAVAILABLE");diagnostics(loc);unavailable(loc);return;}
        require(r.has("name")&&!kind.equals("UNKNOWN"),"REFERENCE","exact reference name/kind");String form=str(loc,"form");
        switch(form){
            case "PACKAGE"->{shape(loc,"status form","");require(kind.equals("PACKAGE"),"REFERENCE","package locator kind");}
            case "PACKAGE_OBJECT"->{shape(loc,"status form name","");require(Set.of("TYPE","ALIAS","FUNCTION","VARIABLE","CONSTANT","BUILTIN").contains(kind),"REFERENCE","package object kind");equal(loc.get("name"),r.get("name"),"REFERENCE","package object name");}
            case "NAMED_MEMBER"->{shape(loc,"status form owner member_kind member","");require(Set.of("METHOD","INTERFACE_METHOD","FIELD").contains(kind)&&kind.equals(str(loc,"member_kind"))&&!str(loc,"owner").isEmpty(),"REFERENCE","member kind/owner");equal(loc.get("member"),r.get("name"),"REFERENCE","member name");}
            case "OBJECT_PATH"->{shape(loc,"status form codec path","");require(str(loc,"codec").equals("x-tools-objectpath-v0.50.0")&&!str(loc,"path").isEmpty(),"REFERENCE","objectpath codec/path");}
            case "UNIVERSE_OBJECT"->{shape(loc,"status form name","");require(scope.equals("PREDECLARED"),"REFERENCE","universe origin");equal(loc.get("name"),r.get("name"),"REFERENCE","universe name");}
            default->throw new IllegalArgumentException("SHAPE: locator form");
        }
        if(scope.equals("PREDECLARED")){boolean error=form.equals("NAMED_MEMBER")&&kind.equals("INTERFACE_METHOD")&&str(loc,"owner").equals("error")&&str(loc,"member").equals("Error");require(error||form.equals("UNIVERSE_OBJECT")&&Set.of("TYPE","ALIAS","CONSTANT","BUILTIN","NIL").contains(kind),"REFERENCE","predeclared member");}else require(!kind.equals("NIL")&&!form.equals("UNIVERSE_OBJECT"),"REFERENCE","nonlocal universe");
    }
    private void owner(JsonNode r,Set<String> visiting){
        String id=str(r,"id");require(visiting.add(id),"OWNER","containment cycle");JsonNode d=r.get("data"),o=local(d.get("owner"),"");String f=str(o,"family");require(Set.of("package","declaration").contains(f),"OWNER","owner family");
        if(str(r,"family").equals("declaration")){
            String kind=str(d,"kind"),okind=f.equals("declaration")?str(o.get("data"),"kind"):"PACKAGE";
            if(Set.of("FUNCTION","INIT_FUNCTION","GLOBAL_VAR","GLOBAL_CONST","INITIALIZER").contains(kind))require(f.equals("package"),"OWNER","package declaration owner");
            if(Set.of("METHOD","FIELD","INTERFACE_METHOD").contains(kind))require(TYPES.contains(okind),"OWNER","member type owner");
            if(kind.equals("LOCAL_BINDING"))require(CALLABLE.contains(okind),"OWNER","lexical callable owner");
            if(Set.of("PARAMETER","RESULT").contains(kind)){
                JsonNode od=o.get("data");
                boolean signatureType=TYPES.contains(okind)&&od.path("type_origin").asText().equals("WRITTEN")&&od.path("type_text").asText().stripLeading().matches("(?s)^func\\s*\\(.*")&&slice(od.get("span")).contains(od.path("type_text").asText());
                require(CALLABLE.contains(okind)||signatureType,"OWNER","parameter/result requires callable or source-written function type owner");
            }
            if(kind.equals("CLOSURE"))require(CALLABLE.contains(okind)||okind.equals("INITIALIZER"),"OWNER","closure owner");
            if(kind.equals("DEFINED_TYPE")||kind.equals("ALIAS"))require(f.equals("package")||CALLABLE.contains(okind),"OWNER","type owner");
        }
        if(f.equals("package")){JsonNode file=local(d.get("file"),"file");equal(file.get("data").get("package").get("id"),o.get("id"),"OWNER","package/file owner");}
        else {if(!Set.of("METHOD","FIELD","INTERFACE_METHOD").contains(d.path("kind").asText())){equal(o.get("data").get("file"),d.get("file"),"OWNER","lexical owner file");JsonNode os=o.get("data").get("span"),s=d.get("span");require(number(os,"start")<=number(s,"start")&&number(os,"end")>=number(s,"end"),"OWNER","lexical containment");}owner(o,visiting);}
        visiting.remove(id);
    }
    private void relation(JsonNode r){
        JsonNode d=r.get("data"),ki=r.get("key").get("ingredients");
        require(str(d,"kind").equals("IMPLEMENTS"),"SHAPE","candidate relations disabled in core");
        shape(d,"kind source target diagnostic_refs form source_instance_witness target_instance_witness universe analysis","");
        oneOf(str(d,"form"),"VALUE|POINTER");
        require(str(d,"universe").equals("MODULE_NAMED_TYPES_AND_OBSERVED_INSTANCES")&&str(d,"analysis").equals("GO_TYPES_IMPLEMENTS"),"SHAPE","implements analysis");
        equal(ki.get("relation_kind"),d.get("kind"),"IDENTITY","relation kind");
        equal(ki.get("form"),d.get("form"),"IDENTITY","relation form");
        for(String side:List.of("source","target")){
            JsonNode endpoint=local(d.get(side),"declaration");
            require(str(endpoint.get("data"),"kind").equals("DEFINED_TYPE"),"REFERENCE","implements named endpoint");
            equal(ki.get(side).get("id"),d.get(side).get("id"),"IDENTITY","relation endpoint");
            JsonNode w=d.get(side+"_instance_witness"),identity=ki.get(side+"_instance");
            if(str(w,"kind").equals("NONGENERIC")){
                shape(w,"kind","");
                require(identity.isTextual()&&identity.asText().equals("UNINSTANTIATED_NOT_GENERIC"),"IDENTITY","nongeneric witness identity");
                require(endpoint.get("data").get("type_parameters").isEmpty(),"SEMANTIC_STATE","generic endpoint needs observed instance");
            }else{
                shape(w,"kind occurrence","");require(str(w,"kind").equals("OBSERVED_INSTANCE"),"SHAPE","witness");
                JsonNode occurrence=local(w.get("occurrence"),"occurrence"),od=occurrence.get("data");
                require(str(od,"kind").equals("TYPE_USE")&&str(od,"type_status").equals("KNOWN")&&str(od,"instance_state").equals("CONCRETE"),"SEMANTIC_STATE","concrete TYPE_USE witness required");
                require(od.has("type_argument_texts")&&!od.get("type_argument_texts").isEmpty(),"SEMANTIC_STATE","instance arguments required");
                require(identity.isObject(),"IDENTITY","observed witness identity");
                equal(identity.get("id"),occurrence.get("id"),"IDENTITY","instance witness key/data");
                JsonNode target=local(od.get("target"),"declaration");Set<String> seen=new HashSet<>();
                while(str(target.get("data"),"kind").equals("ALIAS")){
                    require(seen.add(str(target,"id")),"REFERENCE","alias cycle");
                    target=local(target.get("data").get("alias_target"),"declaration");
                }
                equal(target.get("id"),endpoint.get("id"),"REFERENCE","instance witness endpoint");
            }
        }
        diagnostics(d);
    }
    private void reconcile(JsonNode file){
        JsonNode inv=file.get("data").get("inventory");shape(inv,"status categories","");oneOf(str(inv,"status"),"OBSERVED|PARTIAL|UNOBSERVABLE");require(inv.get("categories").isArray(),"INVENTORY","categories");if(str(inv,"status").equals("PARTIAL"))loss=true;
        if(str(file.get("data"),"semantic_inclusion").equals("SELECTED")&&str(inv,"status").equals("UNOBSERVABLE")){unavailable(file.get("data"));}
        Map<String,Long> emitted=new HashMap<>();Set<String> applicationSpans=new HashSet<>();
        for(JsonNode r:fileRecords.getOrDefault(str(file,"id"),List.of())){JsonNode d=r.get("data");String f=str(r,"family"),cat=null;if(f.equals("declaration"))cat="DECLARATION";if(f.equals("occurrence")){cat=str(d,"kind");if(Set.of("CALL","CONVERSION","UNCLASSIFIED_APPLICATION").contains(cat)){cat="CALL_EXPR";require(applicationSpans.add(token(d.get("span"))),"DUPLICATE","application disposition");}}if(cat!=null)emitted.merge(cat,1L,Long::sum);}
        Set<String> found=new HashSet<>();for(JsonNode row:inv.get("categories")){String cat=str(row,"category");require(CATEGORIES.contains(cat)&&found.add(cat),"INVENTORY","category duplicate/kind");if(str(inv,"status").equals("UNOBSERVABLE")){shape(row,"category reason","");continue;}shape(row,"category observed emitted excluded unavailable reasons","");for(String n:List.of("observed","emitted","excluded","unavailable"))require(number(row,n)>=0,"INVENTORY","negative count");require(number(row,"observed")==number(row,"emitted")+number(row,"excluded")+number(row,"unavailable"),"INVENTORY","disposition sum");require(number(row,"emitted")==emitted.getOrDefault(cat,0L),"INVENTORY","emitted count "+cat);if(number(row,"unavailable")>0)unavailable(file.get("data"));require(row.get("reasons").isArray(),"INVENTORY","reasons");for(JsonNode reason:row.get("reasons")){shape(reason,"code count","");require(number(reason,"count")>0,"INVENTORY","reason count");}}
        require(found.equals(CATEGORIES),"INVENTORY","all eight categories required");
    }
    private void initializerGroups(){
        Map<String,List<JsonNode>> groups=new HashMap<>();Set<String> sourceOperations=new HashSet<>();
        for(JsonNode r:index.values())if(str(r,"family").equals("declaration")&&str(r.get("data"),"kind").equals("INITIALIZER")){
            JsonNode d=r.get("data");String pkg=str(d.get("owner"),"id");groups.computeIfAbsent(pkg,k->new ArrayList<>()).add(d);
            String op=token(d.get("value_spec_span"))+":"+number(d,"rhs_index");require(sourceOperations.add(op),"DUPLICATE","initializer RHS operation");
            for(JsonNode lhs:d.get(d.has("initializes")?"initializes":"lhs_candidates")){JsonNode target=local(lhs,"declaration");equal(target.get("data").get("owner"),d.get("owner"),"OWNER","initializer LHS package");equal(target.get("data").get("file"),d.get("file"),"SOURCE","initializer LHS file");}
        }
        for(List<JsonNode> rows:groups.values()){
            Set<Long> ordinals=new HashSet<>();boolean unknown=false;
            for(JsonNode d:rows){if(str(d,"initializer_order_status").equals("UNAVAILABLE"))unknown=true;else require(ordinals.add(number(d,"initializer_order")),"DUPLICATE","package initializer ordinal");}
            require(!unknown||ordinals.isEmpty(),"SEMANTIC_STATE","partial package ordering cannot publish ordinals");
            if(!unknown)for(long i=0;i<rows.size();i++)require(ordinals.contains(i),"SEMANTIC_STATE","package initializer order must be complete");
        }
    }
}
