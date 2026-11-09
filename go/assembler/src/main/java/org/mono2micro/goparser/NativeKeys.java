package org.mono2micro.goparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.function.Function;
import org.mono2micro.parser.identity.*;
import static org.mono2micro.goparser.Json.*;

final class NativeKeys {
    static final Map<String,IdentityKind> KINDS = Map.of("package",IdentityKind.PACKAGE,"file",IdentityKind.FILE,
            "declaration",IdentityKind.DECLARATION,"occurrence",IdentityKind.OCCURRENCE,"diagnostic",IdentityKind.DIAGNOSTIC,"relation",IdentityKind.RELATION);
    static SemanticKey semantic(JsonNode key, String context, Function<JsonNode,String> resolve, boolean assembled) {
        shape(key,"kind ingredients","");
        IdentityKind kind = Arrays.stream(IdentityKind.values()).filter(k -> k.prefix().equals(str(key,"kind"))).findFirst().orElseThrow(() -> new IllegalArgumentException("IDENTITY: kind"));
        JsonNode in = key.get("ingredients");
        String required = switch(kind) {
            case PACKAGE -> "context import_path";
            case FILE -> "context path";
            case DECLARATION -> "context file start end declaration_kind slot";
            case OCCURRENCE -> "context file start end occurrence_kind slot";
            case DIAGNOSTIC -> "context code anchor start end ordinal";
            case RELATION -> str(in,"relation_kind").equals("IMPLEMENTS") ? "context relation_kind source target form source_instance target_instance" : "context relation_kind source target";
        };
        shape(in,required,"");require(str(in,"context").equals(context)&&hash(context),"IDENTITY","context");
        TreeMap<String,String> values = new TreeMap<>();
        in.fields().forEachRemaining(e -> {
            String name=e.getKey();JsonNode v=e.getValue();
            if (Set.of("file","source","target","anchor").contains(name) || v.isObject()) {
                shape(v,assembled?"id":"key",""); values.put(name,resolve.apply(v));
            } else if (Set.of("start","end","slot","ordinal").contains(name)) {
                require(v.isIntegralNumber()&&v.longValue()>=0,"IDENTITY","nonnegative numeric ingredient");values.put(name,v.asText());
            } else {require(v.isTextual(),"IDENTITY","string ingredient");values.put(name,v.textValue());}
        });
        return new SemanticKey("go-id-v1",kind,values);
    }
    static ObjectNode finalKey(JsonNode key, Function<JsonNode,String> resolve) {
        ObjectNode result=key.deepCopy();ObjectNode in=(ObjectNode)result.get("ingredients");
        List<String> fields=new ArrayList<>();in.fieldNames().forEachRemaining(fields::add);
        for(String name:fields)if(in.get(name).isObject())in.set(name,obj("id",resolve.apply(in.get(name))));
        return result;
    }
    static void family(JsonNode record) {
        IdentityKind k=KINDS.get(str(record,"family"));require(k!=null,"SHAPE","record family");
        require(str(record.get("key"),"kind").equals(k.prefix()),"IDENTITY","family/key kind");
    }
    private NativeKeys() {}
}
