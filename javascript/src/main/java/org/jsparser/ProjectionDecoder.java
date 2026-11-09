package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.jsparser.common.Hashing;
import org.jsparser.identity.Keys;
import org.jsparser.source.*;

/** Schema-directed conversion. Literal fields are never interpreted by suffix or spelling. */
public final class ProjectionDecoder {
    public static final Map<String,String> DEFINITIONS=Map.ofEntries(
        Map.entry("ENTITY","entity"),Map.entry("TYPE_DETAIL","native_type"),Map.entry("EXECUTABLE_DETAIL","executable"),Map.entry("FIELD_DETAIL","field"),
        Map.entry("LEXICAL_FACT","lexical_fact"),Map.entry("COMMENT_FACT","comment_fact"),Map.entry("INVOCATION_SITE","site"),Map.entry("SOURCE_RELATION","relation"),
        Map.entry("SCOPE_DETAIL","scope_detail"),Map.entry("BINDING_DETAIL","binding_detail"),Map.entry("DECLARATION","declaration"),Map.entry("PATTERN","pattern"),
        Map.entry("REFERENCE","reference_detail"),Map.entry("CAPTURE","capture"),Map.entry("ORDERED_SEQUENCE","ordered_sequence"),Map.entry("ARRAY_ELEMENT","array_element"),
        Map.entry("PROPERTY_OCCURRENCE","property_occurrence"),Map.entry("MODULE_OCCURRENCE","module_occurrence"),Map.entry("STRUCTURAL_RELATION","structural_relation"),
        Map.entry("LITERAL","literal"),Map.entry("EVIDENCE","evidence"),Map.entry("DIAGNOSTIC","diagnostic"),Map.entry("REGION_PROPOSAL","region"),Map.entry("MAP_PROPOSAL","source_map"));
    public static final Map<String,String> PREFIX=Map.ofEntries(Map.entry("LEXICAL_FACT","lexical"),Map.entry("COMMENT_FACT","comment"),Map.entry("INVOCATION_SITE","invocation"),Map.entry("SOURCE_RELATION","relation"),Map.entry("DECLARATION","declaration"),Map.entry("PATTERN","pattern"),Map.entry("REFERENCE","reference"),Map.entry("CAPTURE","capture"),Map.entry("ORDERED_SEQUENCE","sequence"),Map.entry("ARRAY_ELEMENT","array-element"),Map.entry("PROPERTY_OCCURRENCE","property"),Map.entry("MODULE_OCCURRENCE","module-occurrence"),Map.entry("STRUCTURAL_RELATION","relation"),Map.entry("LITERAL","literal"),Map.entry("EVIDENCE","evidence"),Map.entry("DIAGNOSTIC","diagnostic"),Map.entry("REGION_PROPOSAL","region"),Map.entry("MAP_PROPOSAL","source-map"));
    public static final Map<String,String> FAMILY=Map.ofEntries(Map.entry("DECLARATION","JS.DECLARATION"),Map.entry("PATTERN","JS.PATTERN"),Map.entry("REFERENCE","JS.REFERENCE"),Map.entry("CAPTURE","JS.CAPTURE"),Map.entry("INVOCATION_SITE","JS.INVOCATION"),Map.entry("ARRAY_ELEMENT","JS.ARRAY_ELEMENT"),Map.entry("PROPERTY_OCCURRENCE","JS.PROPERTY"),Map.entry("MODULE_OCCURRENCE","JS.MODULE"),Map.entry("STRUCTURAL_RELATION","JS.STRUCTURAL"),Map.entry("LITERAL","JS.LITERAL"),Map.entry("COMMENT_FACT","JS.COMMENT"));
    public final SourceDocument source;
    public final String context,region,parseUnit;
    public final int offset,length;
    private final Keys keys;
    private JsonNode sourceMap;
    private final JsonNode defs;
    private final Set<String> allowed;
    private final Map<String,JsonNode> raw=new LinkedHashMap<>();
    private final Map<String,ObjectNode> identities=new HashMap<>();
    private final Set<String> computing=new HashSet<>();
    private final Map<String,String> sourceOwners=new HashMap<>();
    private record EvidenceGroup(JsonNode span,boolean present,JsonNode kind,JsonNode rule) {}
    private final Map<Boolean,List<String>> evidenceOrder=new HashMap<>();
    private final Map<String,Integer> evidencePositions=new HashMap<>(),evidenceOrdinals=new HashMap<>();
    private final Map<EvidenceGroup,Integer> evidenceCounts=new HashMap<>();
    private static final class DeclarationGroup {
        final List<String> handles=new ArrayList<>();final Map<String,Integer> counts=new HashMap<>();int next;
    }
    private final Map<JsonNode,DeclarationGroup> declarationGroups=new HashMap<>();
    private final Map<String,Integer> declarationPositions=new HashMap<>(),declarationOrdinals=new HashMap<>();
    private final Map<Boolean,Integer> nextEvidence=new HashMap<>();
    long ordinalIndexEntries,ordinalGroupSteps;
    public final List<JsonNode> observations=new ArrayList<>(),blocks=new ArrayList<>();
    public final Map<String,ObjectNode> values=new LinkedHashMap<>();
    public final Map<String,String> kinds=new LinkedHashMap<>();
    public ProjectionDecoder(SourceDocument source,String context,String region,String parseUnit,int offset,int length,Keys keys,JsonNode defs,Set<String> allowed,List<JsonNode> lines) {
        this.source=source;this.context=context;this.region=region;this.parseUnit=parseUnit;this.offset=offset;this.length=length;this.keys=keys;this.defs=defs;this.allowed=allowed;
        if(offset<0||length<0)throw new IllegalArgumentException("NEGATIVE_SOURCE_RANGE");
        for(JsonNode line:lines) {
            String channel=line.path("channel").asText();JsonNode r=line.path("record");
            if(channel.equals("CANDIDATE_BATCH")){observations.add(r);continue;}
            if(channel.equals("BLOCK_OBSERVATION_BATCH")){blocks.add(r);continue;}
            String handle=Json.str(r,"handle"),kind=Json.str(r,"record_kind");
            if(!DEFINITIONS.containsKey(kind)||raw.putIfAbsent(handle,r.path("value"))!=null)throw new IllegalArgumentException("UNKNOWN_KIND_OR_DUPLICATE_HANDLE");kinds.put(handle,kind);
            if(kind.equals("EVIDENCE")){var order=evidenceOrder.computeIfAbsent(r.path("value").has("span"),ignored->new ArrayList<>());evidencePositions.put(handle,order.size());order.add(handle);ordinalIndexEntries++;}
            if(kind.equals("DECLARATION")){var group=declarationGroups.computeIfAbsent(r.path("value").path("span"),ignored->new DeclarationGroup());declarationPositions.put(handle,group.handles.size());group.handles.add(handle);ordinalIndexEntries++;}
        }
        for(var entry:raw.entrySet())if(entry.getValue().has("source_scope_ref")) {
            String kind=kinds.get(entry.getKey());JsonNode value=entry.getValue(),scope=value.path("source_scope_ref");
            if(!(kind.equals("LITERAL")||kind.equals("ORDERED_SEQUENCE")&&value.path("kind").asText().equals("ARRAY_ELEMENTS")||kind.equals("PATTERN")&&Set.of("OBJECT","ARRAY","ASSIGNMENT","REST").contains(value.path("kind").asText())&&!value.has("binding_id")&&!value.has("reference_id")))throw new IllegalArgumentException("SOURCE_SCOPE_PROJECTION_KIND");
            Json.keys(scope,"local_ref");String handle=Json.str(scope,"local_ref");JsonNode target=raw.get(handle);
            if(target==null||!"ENTITY".equals(kinds.get(handle))||!Set.of("PROGRAM","SCOPE").contains(target.path("kind").asText()))throw new IllegalArgumentException("SOURCE_SCOPE_PROJECTION_TARGET");
        }
    }
    public ProjectionDecoder mapped(JsonNode map) {DevelopmentAnalysis.verifyMap(map,source);this.sourceMap=map;evidenceCounts.clear();evidenceOrdinals.clear();nextEvidence.clear();return this;}
    public void decode() {decode(false);}
    public void decode(boolean releaseRaw) {
        for(String h:raw.keySet())if(defines(kinds.get(h)))identity(h);
        for(String h:new ArrayList<>(raw.keySet())) {
            String kind=kinds.get(h);ObjectNode value=(ObjectNode)convert(raw.get(h),Json.obj("$ref","#/$defs/"+DEFINITIONS.get(kind)),true);
            if(defines(kind)){ObjectNode id=identity(h);if(kind.equals("DIAGNOSTIC"))value.put("diagnostic_id",id.path("id").asText());else value.setAll(id);}
            if(kind.equals("ENTITY"))value.set("extension_refs",Json.arr());
            if(sourceMap!=null) {
                JsonNode rv=raw.get(h);
                if((rv.has("span")||rv.has("declaration_span"))&&defs.path(DEFINITIONS.get(kind)).path("properties").has("source_segments")) {
                    JsonNode sp=rv.path(rv.has("span")?"span":"declaration_span").path("local_span");value.set("source_segments",SourceMaps.slices(source,sourceMap,sp.path("start_utf16").asInt(),sp.path("end_utf16").asInt()));value.set("source_map_id",sourceMap.path("id"));
                }
            }
            if(sourceMap!=null&&defs.path(DEFINITIONS.get(kind)).path("properties").has("source_extent")){JsonNode rv=raw.get(h);if(rv.has("span")||rv.has("declaration_span"))attachView(value,rv.path(rv.has("span")?"span":"declaration_span"));}
            verifySlices(value,kind);values.put(h,value);
            if(releaseRaw) {
                JsonNode original=raw.get(h);
                if(kind.equals("CAPTURE"))raw.put(h,Json.obj("reference_ids",original.path("reference_ids")));
                else if(kind.equals("ENTITY")&&original.has("implicit_anchor_id"))raw.put(h,Json.obj("implicit_anchor_id",original.path("implicit_anchor_id")));
                else raw.remove(h);
            }
        }
    }
    void attachView(ObjectNode value,JsonNode local){
        if(sourceMap==null||!sourceMap.path("extractor_binding").asText().startsWith("source-view-v1:"))return;
        JsonNode sp=local.path("local_span");int a=sp.path("start_utf16").asInt(),b=sp.path("end_utf16").asInt();
        value.set("source_segments",SourceMaps.slices(source,sourceMap,a,b));value.set("source_map_id",sourceMap.path("id"));
        String extent="OBSERVED_SEGMENTS";for(JsonNode segment:sourceMap.path("segments"))if(segment.path("reason_code").asText().equals("FUNCTION_BODY_PREFIX_V1")&&b>segment.path("virtual_start_utf16").asInt())extent="SYNTHETICALLY_CLOSED_PREFIX";
        value.put("source_extent",extent);
    }
    private boolean defines(String kind){return kind.equals("ENTITY")||PREFIX.containsKey(kind);}
    public String ref(JsonNode ref) {
        if(ref.has("host_ref")){Json.keys(ref,"host_ref");String id=Json.str(ref,"host_ref");if(!allowed.contains(id))throw new IllegalArgumentException("UNAUTHORIZED_HOST_REF:"+id);return id;}
        Json.keys(ref,"local_ref");String h=Json.str(ref,"local_ref");
        if(!kinds.containsKey(h)||!defines(kinds.get(h)))throw new IllegalArgumentException("STALE_OR_NONDEFINING_LOCAL_REF:"+h);
        return identity(h).path("id").asText();
    }
    public ObjectNode publicSpan(JsonNode projected) {
        Json.keys(projected,"local_span");JsonNode s=projected.path("local_span");Json.keys(s,"start_utf16","end_utf16");
        int start=Math.toIntExact(Json.integer(s,"start_utf16",length)),end=Math.toIntExact(Json.integer(s,"end_utf16",length));
        if(sourceMap!=null)return SourceMaps.enclosing(source,SourceMaps.slices(source,sourceMap,start,end));
        SourceSpan span=source.coordinates().spanFromUtf16(source.fileId(),Math.addExact(offset,start),Math.addExact(offset,end));return spanNode(span);
    }
    public static ObjectNode spanNode(SourceSpan s) {return Json.obj("file_id",s.fileId(),"start_utf8_byte",s.startUtf8Byte(),"end_utf8_byte",s.endUtf8Byte(),"start_original_byte",s.startOriginalByte(),"end_original_byte",s.endOriginalByte(),"start_position",Json.obj("line",s.startPosition().line(),"column",s.startPosition().column()),"end_position",Json.obj("line",s.endPosition().line(),"column",s.endPosition().column()));}
    private ObjectNode identity(String h) {
        if(identities.containsKey(h))return identities.get(h);
        if(!computing.add(h))throw new IllegalArgumentException("IDENTITY_DEPENDENCY_CYCLE:"+h);
        JsonNode v=raw.get(h);String kind=kinds.get(h);ObjectNode id;
        if(kind.equals("ENTITY")) {
            String nativeKind=v.path("kind").asText();
            if(nativeKind.equals("PROGRAM"))id=keys.record("program","parse_unit",parseUnit);
            else if(v.path("origin").asText().equals("LANGUAGE_IMPLICIT"))id=keys.record(nativeKind.toLowerCase(Locale.ROOT),"anchor",ref(v.path("implicit_anchor_id")),"context",context,"implicit_rule",v.path("implicit_reason_code").asText());
            else if(nativeKind.equals("BINDING"))id=keys.record("binding","scope",ref(v.path("owner_id")),"identifier",Json.str(v,"name"),"binding_namespace","LEXICAL");
            else {
                String prefix=switch(nativeKind){case "CLASS"->"type";case "EXECUTABLE"->"exec";default->nativeKind.toLowerCase(Locale.ROOT);};
                JsonNode sp=publicSpan(v.path("span"));id=keys.record(prefix,"file",source.fileId(),"context",context,"region",region,"native_kind",nativeKind,"owner",ref(v.path("owner_id")),"start_original_byte",sp.path("start_original_byte").asText(),"end_original_byte",sp.path("end_original_byte").asText(),"role_ordinal","0");
            }
        } else if(kind.equals("CAPTURE"))id=keys.record("capture","capturing_executable",ref(v.path("capturing_executable_id")),"binding",ref(v.path("binding_id")),"capture_kind",v.path("capture_kind").asText());
        else if(kind.equals("REGION_PROPOSAL")) {
            JsonNode s=publicSpan(v.path("content_span"));id=keys.record("region","file",source.fileId(),"container_kind",v.path("container_kind").asText(),"language",v.path("language").asText(),"region_role",v.path("region_role").asText(),"region_form",v.path("region_form").asText(),"source_anchor",Json.canonical(Json.arr(Json.arr(s.path("start_original_byte"),s.path("end_original_byte")))),"extractor_binding",v.path("extractor_binding").asText());
        } else if(kind.equals("MAP_PROPOSAL")) {
            JsonNode segments=convert(v.path("segments"),defs.path("source_map").path("properties").path("segments"),false);
            id=keys.record("source-map","file",source.fileId(),"context",context,"extractor_binding",v.path("extractor_binding").asText(),"virtual_text_sha256",Hashing.sha256Hex(v.path("virtual_text").asText()),"segments_sha256",Keys.hash(segments));
        } else if(kind.equals("EVIDENCE")) {
            List<String> inputs=new ArrayList<>();for(JsonNode r:v.path("input_ids"))inputs.add(ref(r));Collections.sort(inputs);
            // The same bytes may be observed under different policies. Qualify the identity input,
            // while preserving the published source/declaration evidence inputs used by R8.
            JsonNode anchor=Json.obj("input_ids",inputs,"context",context,"source_span",v.has("span")?publicSpan(v.path("span")):Json.obj());
            if(sourceMap!=null)((ObjectNode)anchor).put("parse_unit",parseUnit);
            // Distinct evidence observations at the same source anchor retain a stable, source-ordered ordinal.
            int ordinal=evidenceOrdinal(h);
            id=keys.record("evidence","evidence_kind",v.path("kind").asText(),"input_anchor",Json.canonical(anchor),"rule_or_none",v.path("rule_id").asText("<none>"),"occurrence_ordinal",Integer.toString(ordinal));
        } else if(kind.equals("DIAGNOSTIC"))id=keys.record("diagnostic","code",v.path("code").asText(),"category",v.path("category").asText(),"stage",v.path("stage").asText(),"context_or_none",context,"region_or_none",region,"source_anchor",v.has("location")?Json.canonical(publicSpan(v.path("location"))):Json.canonical(Json.arr(source.fileId())),"parameters",Json.canonical(v.path("parameters")),"related_facts",Json.canonical(Json.arr()));
        else {
            JsonNode s=publicSpan(v.path("span"));String owner=sourceOwner(h);
            // Distinct detail roles can share an exact anchor (e.g. a file containing only one class).
            // Allocate their source-stable role ordinal before generating identity; never edit keys later.
            int ordinal=kind.equals("DECLARATION")?declarationOrdinal(h):0;
            id=keys.record(PREFIX.get(kind),"file",source.fileId(),"context",context,"region",region,"family",FAMILY.getOrDefault(kind,kind),"source_owner",owner,"start_original_byte",s.path("start_original_byte").asText(),"end_original_byte",s.path("end_original_byte").asText(),"role_ordinal",Integer.toString(ordinal));
        }
        computing.remove(h);identities.put(h,id);return id;
    }
    private int evidenceOrdinal(String handle) {
        // The legacy mapped predicate short-circuits on span presence before converting a prior span.
        boolean present=raw.get(handle).has("span");List<String> order=evidenceOrder.get(present);
        int target=evidencePositions.get(handle),next=nextEvidence.getOrDefault(present,0);
        while(next<=target){
            String current=order.get(next);JsonNode row=raw.get(current);
            JsonNode span=sourceMap==null?row.path("span"):row.has("span")?publicSpan(row.path("span")):com.fasterxml.jackson.databind.node.MissingNode.getInstance();
            EvidenceGroup key=new EvidenceGroup(span,sourceMap!=null&&row.has("span"),row.path("kind"),row.path("rule_id"));
            int ordinal=evidenceCounts.getOrDefault(key,0);evidenceCounts.put(key,ordinal+1);evidenceOrdinals.put(current,ordinal);next++;ordinalGroupSteps++;
        }
        nextEvidence.put(present,next);
        return evidenceOrdinals.get(handle);
    }
    private int declarationOrdinal(String handle) {
        DeclarationGroup group=declarationGroups.get(raw.get(handle).path("span"));int target=declarationPositions.get(handle);
        while(group.next<=target){
            int position=group.next;String current=group.handles.get(position),owner=sourceOwner(current);
            // Owner resolution can recurse; insertion position, never recursion order, decides the ordinal.
            if(group.next!=position)continue;
            int ordinal=group.counts.getOrDefault(owner,0);group.counts.put(owner,ordinal+1);declarationOrdinals.put(current,ordinal);group.next++;ordinalGroupSteps++;
        }
        return declarationOrdinals.get(handle);
    }
    public String sourceOwner(String h) {
        String owner=sourceOwners.get(h);if(owner==null){owner=computeSourceOwner(h);sourceOwners.put(h,owner);}return owner;
    }
    private String computeSourceOwner(String h) {
        JsonNode v=raw.get(h);String kind=kinds.get(h);
        for(String field:List.of("owner_id","caller_id","capturing_executable_id","source_entity_id","containment_owner_id"))if(v.has(field))return ref(v.path(field));
        if(kind.equals("DECLARATION")&&v.path("kind").asText().equals("PROGRAM_DETAIL"))return ref(v.path("base_entity_id"));
        if(kind.equals("PATTERN")&&v.has("binding_id")) {String bh=v.path("binding_id").path("local_ref").asText();return ref(raw.get(bh).path("owner_id"));}
        if(kind.equals("PATTERN")&&v.has("reference_id"))return ref(raw.get(v.path("reference_id").path("local_ref").asText()).path("owner_id"));
        if(kind.equals("ARRAY_ELEMENT"))return sourceOwner(v.path("sequence_id").path("local_ref").asText());
        if(kind.equals("LEXICAL_FACT"))return ref(v.path("target_id"));
        if(v.has("source_scope_ref"))return ref(v.path("source_scope_ref"));
        return ref(Json.obj("local_ref",scopeHandle(v.path("span"))));
    }
    private String scopeHandle(JsonNode span) {
        int start=span.path("local_span").path("start_utf16").asInt(),end=span.path("local_span").path("end_utf16").asInt();String best="program";int width=Integer.MAX_VALUE;
        for(String h:raw.keySet())if(kinds.get(h).equals("ENTITY")&&List.of("SCOPE","PROGRAM").contains(raw.get(h).path("kind").asText())) {
            JsonNode p=raw.get(h).path("span").path("local_span");int a=p.path("start_utf16").asInt(),b=p.path("end_utf16").asInt();
            if(a<=start&&b>=end&&b-a<=width){best=h;width=b-a;}
        }
        return best;
    }
    private JsonNode convert(JsonNode value,JsonNode schema,boolean top) {
        if(schema.has("$ref")) {
            String name=schema.path("$ref").asText().replace("#/$defs/","");
            if(name.equals("id"))return Json.node(ref(value));
            if(name.equals("span"))return publicSpan(value);
            if(name.equals("resolution")) {
                String state=Json.str(value,"work_state");
                if(state.equals("LOCAL_COMPLETE")){Json.keys(value,"work_state","result");return convert(value.path("result"),defs.path("resolution"),false);}
                Json.keys(value,"work_state","question_kind","reason_code","evidence_refs","local_hints");
                if(!state.equals("HOST_REQUIRED")||!Set.of("LEXICAL_BINDING","CALLABLE_DECLARATION","MODULE_FILE","MODULE_EXPORT","LOADER_BINDING","STRUCTURAL_TARGET").contains(value.path("question_kind").asText()))throw new IllegalArgumentException("RESOLUTION_UNION");
                ObjectNode result=value.deepCopy();result.set("evidence_refs",convert(value.path("evidence_refs"),Json.obj("type","array","items",Json.obj("$ref","#/$defs/id")),false));
                result.set("local_hints",convert(value.path("local_hints"),Json.obj("type","array","items",Json.obj("$ref","#/$defs/concrete_reference")),false));return result;
            }
            return convert(value,defs.path(name),top);
        }
        if(schema.has("pattern")&&schema.path("pattern").asText().startsWith("^diagnostic:"))return Json.node(ref(value));
        if(value.isArray()) {ArrayNode result=Json.arr();for(JsonNode n:value)result.add(convert(n,schema.path("items"),false));return result;}
        if(value.isObject()) {
            JsonNode properties=schema.path("properties");
            if(schema.has("oneOf")) {ObjectNode merged=Json.obj();for(JsonNode alternative:schema.path("oneOf")){JsonNode a=alternative.has("$ref")?defs.path(alternative.path("$ref").asText().replace("#/$defs/","")):alternative;merged.setAll((ObjectNode)a.path("properties"));}properties=merged;}
            ObjectNode result=Json.obj();Iterator<String> names=value.fieldNames();
            while(names.hasNext()) {
                String field=names.next();if(top&&Set.of("id","semantic_key","diagnostic_id","extension_refs").contains(field))throw new IllegalArgumentException("WORKER_WRITES_HOST_FIELD");
                // Typed private ownership metadata is checked before identity construction;
                // it never becomes a field in the unchanged public native schema.
                if(top&&field.equals("source_scope_ref"))continue;
                JsonNode fieldSchema=properties.path(field);
                if(fieldSchema.isMissingNode()) {if(schema.path("additionalProperties").isObject())fieldSchema=schema.path("additionalProperties");else throw new IllegalArgumentException("UNKNOWN_PROJECTED_FIELD:"+field);}
                result.set(field,convert(value.path(field),fieldSchema,false));
            }
            if(sourceMap!=null)for(String[] pair:new String[][]{{"span","exact_source_slice"},{"declaration_span","exact_source_slice"},{"name_span","exact_name_slice"},{"signature_span","exact_signature_slice"},{"callee_span","exact_callee_slice"},{"span","raw_text"}})if(value.has(pair[0])&&value.has(pair[1])) {
                JsonNode sp=value.path(pair[0]).path("local_span");String virtual=sourceMap.path("virtual_text").asText().substring(sp.path("start_utf16").asInt(),sp.path("end_utf16").asInt());
                if(!virtual.equals(value.path(pair[1]).asText()))throw new IllegalArgumentException("VIRTUAL_SLICE_MISMATCH");
                result.put(pair[1],slice(result.path(pair[0])));
            }
            return result;
        }
        if(value.isNull()||value.isFloatingPointNumber())throw new IllegalArgumentException("PROJECTED_DOMAIN");
        return value.deepCopy();
    }
    private void verifySlices(ObjectNode v,String kind) {
        String[][] pairs={{"span","exact_source_slice"},{"name_span","exact_name_slice"},{"signature_span","exact_signature_slice"},{"callee_span","exact_callee_slice"}};
        for(String[] pair:pairs)if(v.has(pair[0])) {
            String original=slice(v.path(pair[0]));if(v.has(pair[1])&&!v.path(pair[1]).asText().equals(original))throw new IllegalArgumentException("SOURCE_SLICE_MISMATCH:"+kind);
            if(v.has(pair[1])||pair[0].equals("span")&&!kind.equals("EVIDENCE"))v.put(pair[1],original);
        }
        if(kind.equals("EVIDENCE")&&v.has("span")&&v.has("raw_text")&&!slice(v.path("span")).equals(v.path("raw_text").asText()))throw new IllegalArgumentException("EVIDENCE_RAW_MISMATCH");
    }
    public String slice(JsonNode s){int start=source.coordinates().utf16OffsetFromUtf8(s.path("start_utf8_byte").asInt()),end=source.coordinates().utf16OffsetFromUtf8(s.path("end_utf8_byte").asInt());return source.text().substring(start,end);}
    public String id(String h){return identity(h).path("id").asText();}
    public JsonNode raw(String h){return raw.get(h);}
}
