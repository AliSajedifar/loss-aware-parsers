package org.mono2micro.goparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.mono2micro.parser.contract.*;
import org.mono2micro.parser.identity.*;
import static org.mono2micro.goparser.Json.*;

public final class Assembler {
    static final String CONFIG = Hashing.sha256Hex("native-core-v1;strict;no-candidates");
    private final Map<String,JsonNode> facts=new HashMap<>();
    private final Map<String,String> ids=new HashMap<>();
    private final Map<String,SemanticKey> semantics=new HashMap<>();
    private final Set<String> active=new HashSet<>();
    private IdentityService identity=new IdentityService();
    private final Map<JsonNode,JsonNode> shared=new HashMap<>();
    private final Map<JsonNode,JsonNode> rewrittenRefs=new IdentityHashMap<>();
    private String context;

    public void assemble(Path source,Path output,String revision) throws IOException {
        assemble(source,output,revision,Files::newInputStream);
    }
    @FunctionalInterface interface FactsOpener { InputStream open(Path path) throws IOException; }
    // Injection is package-private and used to deterministically test changes
    // between cheap file-size screening and opening the consumed stream.
    void assemble(Path source,Path output,String revision,FactsOpener opener) throws IOException {
        long totalStart=System.nanoTime(),phaseStart=totalStart;
        require(hash(revision),"SHAPE","assembler revision must be source SHA-256");
        require(!Files.exists(output),"INCOMPLETE","destination already exists");
        byte[] inputBytes=Files.readAllBytes(source.resolve("input.json"));JsonNode input=read(inputBytes);
        Validator.input(input);context=Hashing.sha256Hex(inputBytes);
        JsonNode completion=read(source.resolve("complete.json"));
        shape(completion,"version input_sha256 facts_sha256 facts_bytes record_counts transport_status semantic_status producer_exit_code","");
        require(str(completion,"version").equals("go-facts-completion-v1")&&str(completion,"transport_status").equals("COMPLETE")&&number(completion,"producer_exit_code")==0,"INCOMPLETE","producer completion");
        oneOf(str(completion,"semantic_status"),"COMPLETE|PARTIAL");
        require(str(completion,"input_sha256").equals(context),"INCOMPLETE","input digest");
        Path factsPath=source.resolve("facts.ndjson");long length=Files.size(factsPath);
        require(length>0,"INCOMPLETE","final NDJSON LF");
        // No independent prehash. Binding is checked at EOF on exactly the raw
        // bytes consumed by strict decoding. Hash-invalid data may parse first.
        try(var raw=new FactsStream(opener.open(factsPath));
            var reader=new BufferedReader(new InputStreamReader(raw,StandardCharsets.UTF_8.newDecoder()))){
            String line;
            while((line=reader.readLine())!=null){
                require(!line.isEmpty(),"SHAPE","blank NDJSON line");JsonNode r=share(read(line.getBytes(StandardCharsets.UTF_8)));
                shape(r,"family key data","");NativeKeys.family(r);
                String k=token(r.get("key"));require(facts.putIfAbsent(k,r)==null,"DUPLICATE","logical key");
            }
            raw.verify(completion);
            length=raw.count;
        }
        equal(counts(facts.values()),completion.get("record_counts"),"INCOMPLETE","family counts");
        phaseStart=phase("facts-intake",phaseStart);
        System.err.println("counter facts_bytes="+length+" records="+facts.size());
        for(String k:facts.keySet())allocate(k);
        phaseStart=phase("identity",phaseStart);
        List<JsonNode> records=new ArrayList<>();
        for(var iterator=facts.entrySet().iterator();iterator.hasNext();){var e=iterator.next();
            JsonNode r=e.getValue();SemanticKey sk=semantics.get(e.getKey());
            records.add(obj("family",str(r,"family"),"id",ids.get(e.getKey()),"semantic_key",sk.canonicalString(),
                    "key",NativeKeys.finalKey(r.get("key"),this::resolveIngredient),"data",rewrite(r.get("data"))));
            iterator.remove();
        }
        ids.clear();semantics.clear();shared.clear();rewrittenRefs.clear();identity=null;
        phaseStart=phase("rewrite",phaseStart);
        records.sort(Comparator.comparing((JsonNode r)->str(r,"family")).thenComparing(r->str(r,"semantic_key"),M2mCanonical.utf8Order()));
        phaseStart=phase("sort",phaseStart);
        List<String> limitations=new ArrayList<>(List.of("CANDIDATES_DISABLED","DEPENDENCY_BODIES_NOT_EXTRACTED","NO_POINTS_TO","NO_REFLECTION_TARGETS","PRODUCTION_CONTEXT_ONLY"));
        if(str(completion,"semantic_status").equals("PARTIAL"))limitations.add("PARTIAL_SEMANTICS");Collections.sort(limitations);
        JsonNode nativeRoot=obj("contract_version","go-native-v1","identity_version","go-id-v1","analysis",obj("input_sha256",context,"facts_sha256",str(completion,"facts_sha256"),"assembler_revision",revision,"assembler_config_sha256",CONFIG,"semantic_status",str(completion,"semantic_status"),"limitations",limitations),"records",records);
        Files.createDirectories(output.getParent());Files.createDirectory(output);
        Path candidate=output.resolve("native.json.tmp");write(candidate,nativeRoot);
        JsonNode recordCounts=counts(records);
        records.clear();nativeRoot=null;
        phaseStart=phase("native-write",phaseStart);
        // Validate the serialized bytes, never only the pre-serialization tree.
        byte[] actual=Files.readAllBytes(candidate);JsonNode validation=Validator.report(actual,input);
        phaseStart=phase("native-read-parse-validation",phaseStart);
        write(output.resolve("validation.json"),validation);
        require(str(validation,"status").equals("VALID"),"INCOMPLETE","native validation failed: "+validation.get("errors"));
        Files.move(candidate,output.resolve("native.json"));Files.write(output.resolve("input.json"),inputBytes,StandardOpenOption.CREATE_NEW);
        // This report was just computed from our unchanged, locally held actual
        // snapshot. Never substitute a saved/external receipt for this digest.
        write(output.resolve("complete.json"),obj("version","go-native-completion-v1","input_sha256",context,"facts_sha256",str(completion,"facts_sha256"),"native_sha256",str(validation,"native_sha256"),"native_bytes",actual.length,"record_counts",recordCounts,"validation_sha256",Hashing.sha256HexOfFile(output.resolve("validation.json")),"assembler_exit_code",0,"status","COMPLETE","semantic_status",str(completion,"semantic_status")));
        phase("completion",phaseStart);
        phase("assembly-total-inclusive",totalStart);
    }
    private static long phase(String name,long start){long now=System.nanoTime();System.err.printf(Locale.ROOT,"phase %s: %.3f ms%n",name,(now-start)/1e6);return now;}
    private static java.security.MessageDigest sha256(){
        try{return java.security.MessageDigest.getInstance("SHA-256");}
        catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
    static final class FactsStream extends FilterInputStream {
        private final java.security.MessageDigest digest=sha256();
        long count;
        private int last=-1;
        FactsStream(InputStream input){super(input);}
        @Override public int read() throws IOException {
            int value=in.read();
            if(value!=-1){digest.update((byte)value);count++;last=value;}
            return value;
        }
        @Override public int read(byte[] bytes,int offset,int length)throws IOException{
            int n=in.read(bytes,offset,length);
            if(n>0){digest.update(bytes,offset,n);count+=n;last=bytes[offset+n-1]&255;}
            return n;
        }
        void verify(JsonNode completion){
            require(count>0&&last=='\n',"INCOMPLETE","final NDJSON LF");
            require(count==number(completion,"facts_bytes")&&HexFormat.of().formatHex(digest.digest()).equals(str(completion,"facts_sha256")),"INCOMPLETE","consumed facts bytes/hash");
        }
    }
    // Share immutable repeated references, keys and scalar nodes within this one
    // assembly. No content is omitted and no IDs or keys are manufactured here.
    private JsonNode share(JsonNode n){
        if(n.isObject()){
            ObjectNode o=(ObjectNode)n;List<String> names=new ArrayList<>();o.fieldNames().forEachRemaining(names::add);
            for(String name:names)o.set(name,share(o.get(name)));
        }else if(n.isArray()){
            ArrayNode a=(ArrayNode)n;for(int i=0;i<a.size();i++)a.set(i,share(a.get(i)));
        }
        if(n.isValueNode()||n.isArray()&&n.isEmpty()||n.isObject()&&(n.has("scope")||n.has("ingredients")||n.size()==1&&n.has("key"))){
            JsonNode previous=shared.putIfAbsent(n,n);return previous==null?n:previous;
        }
        return n;
    }
    private String allocate(String k) {
        if(ids.containsKey(k))return ids.get(k);
        JsonNode r=facts.get(k);require(r!=null,"REFERENCE","dangling key ingredient");require(active.add(k),"IDENTITY","key cycle");
        SemanticKey sk=NativeKeys.semantic(r.get("key"),context,this::resolveIngredient,false);
        String id=identity.register(sk,Hashing.sha256Hex(bytes(r.get("data")))).value();ids.put(k,id);semantics.put(k,sk);active.remove(k);return id;
    }
    private String resolveIngredient(JsonNode r){return allocate(token(r.get("key")));}
    private JsonNode rewrite(JsonNode n){
        if(n.isObject()){
            if(n.has("scope")&&str(n,"scope").equals("LOCAL")){shape(n,"scope key","");return rewrittenRefs.computeIfAbsent(n,v->obj("scope","LOCAL","id",allocate(token(v.get("key")))));}
            ObjectNode out=MAPPER.createObjectNode();n.fields().forEachRemaining(e->out.set(e.getKey(),rewrite(e.getValue())));return out;
        }
        if(n.isArray()){ArrayNode out=array();n.forEach(v->out.add(rewrite(v)));return out;}return n;
    }
    static ObjectNode counts(Collection<JsonNode> rows){ObjectNode c=obj();NativeKeys.KINDS.keySet().forEach(f->c.put(f,0));for(JsonNode r:rows){String f=str(r,"family");c.put(f,c.get(f).intValue()+1);}return c;}
    public static void validateBundle(Path dir)throws IOException{
        byte[] input=Files.readAllBytes(dir.resolve("input.json"));byte[] nat=Files.readAllBytes(dir.resolve("native.json"));byte[] val=Files.readAllBytes(dir.resolve("validation.json"));JsonNode c=read(dir.resolve("complete.json"));
        shape(c,"version input_sha256 facts_sha256 native_sha256 native_bytes record_counts validation_sha256 assembler_exit_code status semantic_status","");
        require(str(c,"version").equals("go-native-completion-v1")&&str(c,"status").equals("COMPLETE")&&number(c,"assembler_exit_code")==0,"INCOMPLETE","native completion");
        String inputDigest=Hashing.sha256Hex(input);
        require(number(c,"native_bytes")==nat.length&&str(c,"input_sha256").equals(inputDigest)&&str(c,"validation_sha256").equals(Hashing.sha256Hex(val)),"INCOMPLETE","native bundle hashes");
        JsonNode root=read(nat);require(str(root.get("analysis"),"input_sha256").equals(inputDigest),"INCOMPLETE","analysis input hash");
        equal(c.get("semantic_status"),root.get("analysis").get("semantic_status"),"INCOMPLETE","semantic status");equal(c.get("facts_sha256"),root.get("analysis").get("facts_sha256"),"INCOMPLETE","facts digest");
        List<JsonNode> rows=new ArrayList<>();root.get("records").forEach(rows::add);equal(counts(rows),c.get("record_counts"),"INCOMPLETE","native counts");
        JsonNode report=Validator.reportParsed(nat,root,read(input));
        require(str(c,"native_sha256").equals(str(report,"native_sha256")),"INCOMPLETE","native bundle hashes");
        require(str(report,"status").equals("VALID"),"INCOMPLETE",report.toString());equal(read(val),report,"INCOMPLETE","validation receipt");
    }
}
