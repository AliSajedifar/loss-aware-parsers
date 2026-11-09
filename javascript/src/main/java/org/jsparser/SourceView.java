package org.jsparser;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.jsparser.common.Hashing;
import org.jsparser.identity.Keys;
import org.jsparser.source.SourceDocument;

/** Trusted selection boundary. Originals are read only here; restricted content is never retained. */
final class SourceView {
    static final String ROUTE="SOURCE_VIEWS_V1",SCHEMA="javascript-bundle-source-view-1",EXT="javascript-static-semantics-source-view-1",PROFILE="JAVASCRIPT_SOURCE_VIEW_V1";
    final ObjectNode descriptor;final byte[] admitted;final String metadata;
    SourceView(ObjectNode descriptor,byte[] admitted,String metadata){this.descriptor=descriptor;this.admitted=admitted;this.metadata=metadata;}
    static boolean route(JsonNode p){return ROUTE.equals(p.path("route").asText());}
    static boolean projectRoute(JsonNode p){return route(p)||"PROJECT_ROOTS_R9".equals(p.path("route").asText());}
    static boolean active(JsonNode bundle){return SCHEMA.equals(bundle.path("analysis").path("schema_version").asText());}
    static JsonNode schema(Path project,boolean view)throws java.io.IOException{return Json.read(project.resolve(view?"src/main/resources/contracts/source-view-v1/javascript-bundle-source-view-1.schema.json":"src/main/resources/contracts/rc1/javascript-bundle-0.1.0-rc1.schema.json"),2L<<20);}
    static SourceView select(Path root,JsonNode selection)throws Exception {
        ProjectInventory.only(selection,"path","original_sha256","original_byte_length","mode","ranges","members","closure");
        String path=ProjectInventory.safe(Json.str(selection,"path"));Path file=WorkerSession.regular(root,path);
        if(Files.size(file)>ResourceLimits.inputFile())throw new IllegalArgumentException("VIEW_INPUT_CAP");
        byte[] raw=Files.readAllBytes(file);if(raw.length!=selection.path("original_byte_length").asLong()||!Hashing.sha256Hex(raw).equals(Json.str(selection,"original_sha256")))throw new IllegalArgumentException("VIEW_ORIGINAL_BINDING");
        String mode=Json.str(selection,"mode");if(!Set.of("WHOLE","JS_RANGES","JSON_MEMBERS").contains(mode))throw new IllegalArgumentException("VIEW_MODE");
        SourceDocument original=SourceDocument.decode("selection",raw,"UTF-8");ArrayNode ranges=Json.arr();String metadata="";
        if(mode.equals("WHOLE"))ranges.add(Json.obj("start",0,"end",raw.length));
        else if(mode.equals("JS_RANGES"))ranges.addAll((ArrayNode)selection.path("ranges"));
        else {
            Set<String> allowed=new LinkedHashSet<>();for(JsonNode m:selection.path("members"))if(!Set.of("type","dependencies").contains(m.asText())||!allowed.add(m.asText()))throw new IllegalArgumentException("VIEW_METADATA_MEMBER");
            if(allowed.isEmpty())throw new IllegalArgumentException("VIEW_EMPTY_SELECTION");
            ObjectNode values=Json.obj();Set<String> seen=new HashSet<>();
            try(JsonParser parser=Json.MAPPER.getFactory().createParser(raw)){
                if(parser.nextToken()!=JsonToken.START_OBJECT)throw new IllegalArgumentException("VIEW_METADATA_OBJECT");
                while(parser.nextToken()!=JsonToken.END_OBJECT){
                    if(parser.currentToken()!=JsonToken.FIELD_NAME)throw new IllegalArgumentException("VIEW_METADATA_TOKEN");
                    String key=parser.currentName();int start=Math.toIntExact(parser.currentTokenLocation().getByteOffset());
                    if(!seen.add(key))throw new IllegalArgumentException("VIEW_METADATA_DUPLICATE");parser.nextToken();
                    if(allowed.contains(key)){
                        JsonNode value=Json.MAPPER.reader().without(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(parser);int end=Math.toIntExact(parser.currentLocation().getByteOffset());
                        ranges.add(Json.obj("start",start,"end",end,"member",key));values.set(key,value);
                    }else parser.skipChildren();
                }
                if(parser.nextToken()!=null)throw new IllegalArgumentException("VIEW_METADATA_TRAILING");
            }
            metadata=Json.canonical(values);
        }
        if(ranges.isEmpty())throw new IllegalArgumentException("VIEW_EMPTY_SELECTION");
        ArrayNode chunks=Json.arr();java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();int previous=-1,utf16=0;
        for(JsonNode r:ranges){int a=Math.toIntExact(Json.integer(r,"start",raw.length)),b=Math.toIntExact(Json.integer(r,"end",raw.length));
            if(a<0||b<=a||a<previous||b>raw.length)throw new IllegalArgumentException("VIEW_RANGE_ORDER_OR_BOUNDS");
            int sa=mode.equals("WHOLE")?0:original.coordinates().utf16OffsetFromOriginal(a),sb=original.coordinates().utf16OffsetFromOriginal(b);
            var pos=original.coordinates().positionFromUtf16(sa);byte[] chunk=Arrays.copyOfRange(raw,a,b);
            ObjectNode c=Json.obj("original_start",a,"original_end",b,"original_line",pos.line(),"original_column",pos.column(),"admitted_start_utf16",utf16,"admitted_end_utf16",utf16+sb-sa,"byte_length",chunk.length,"sha256",Hashing.sha256Hex(chunk),"content_base64",Base64.getEncoder().encodeToString(chunk));
            if(r.has("member"))c.set("member",r.path("member"));chunks.add(c);bytes.write(chunk);utf16+=sb-sa;previous=b;
        }
        String closure=selection.path("closure").asText("NONE");if(!Set.of("NONE","FUNCTION_BODY_PREFIX_V1").contains(closure)||!closure.equals("NONE")&&!mode.equals("JS_RANGES"))throw new IllegalArgumentException("VIEW_CLOSURE_MODE");
        ObjectNode d=Json.obj("format_version","javascript-source-view-v1","selection",selection,"original_sha256",Hashing.sha256Hex(raw),"original_byte_length",raw.length,"original_hash_verification","TRUSTED_SELECTOR_ONLY_NOT_RECOMPUTABLE_FROM_VIEW","mode",mode,"chunks",chunks,"admitted_sha256",Hashing.sha256Hex(bytes.toByteArray()),"closure",closure,"original_completeness",mode.equals("WHOLE")?"WHOLE":"RESTRICTED_UNOBSERVED_CONTENT","transform_version","ordered-chunks-source-map-v1");
        if(mode.equals("JSON_MEMBERS"))d.setAll(Json.obj("derived_metadata",metadata,"metadata_punctuation","DERIVED_NOT_ORIGINAL"));
        d.put("view_sha256",Keys.hash(d));return new SourceView(d,bytes.toByteArray(),metadata);
    }
    static SourceView restore(JsonNode node){
        ProjectInventory.only(node,"format_version","selection","original_sha256","original_byte_length","original_hash_verification","mode","chunks","admitted_sha256","closure","original_completeness","transform_version","view_sha256","derived_metadata","metadata_punctuation");
        if(!Set.of("WHOLE","JS_RANGES","JSON_MEMBERS").contains(node.path("mode").asText())||!Set.of("NONE","FUNCTION_BODY_PREFIX_V1").contains(node.path("closure").asText())||!node.path("transform_version").asText().equals("ordered-chunks-source-map-v1"))throw new IllegalArgumentException("VIEW_VERSION_OR_MODE");
        ObjectNode d=((ObjectNode)node).deepCopy();String hash=Json.str(d,"view_sha256");d.remove("view_sha256");
        if(!Keys.hash(d).equals(hash)||!d.path("format_version").asText().equals("javascript-source-view-v1"))throw new IllegalArgumentException("VIEW_BINDING");
        java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();int previous=-1,offset=0;
        for(JsonNode c:d.path("chunks")){
            ProjectInventory.only(c,"original_start","original_end","original_line","original_column","admitted_start_utf16","admitted_end_utf16","byte_length","sha256","content_base64","member");
            byte[] raw=Base64.getDecoder().decode(c.path("content_base64").asText());String text=SourceDocument.decode("chunk",raw,"UTF-8").text();
            int a=c.path("original_start").asInt(),b=c.path("original_end").asInt();
            if(a<0||a<previous||b<=a||b>d.path("original_byte_length").asInt()||raw.length!=b-a||raw.length!=c.path("byte_length").asInt()||!Hashing.sha256Hex(raw).equals(c.path("sha256").asText())||c.path("admitted_start_utf16").asInt()!=offset||c.path("admitted_end_utf16").asInt()!=offset+text.length()||c.path("original_line").asInt()<1||c.path("original_column").asInt()<0)throw new IllegalArgumentException("VIEW_CHUNK_CUSTODY");
            bytes.writeBytes(raw);offset+=text.length();previous=b;
        }
        if(bytes.size()==0||!Hashing.sha256Hex(bytes.toByteArray()).equals(d.path("admitted_sha256").asText()))throw new IllegalArgumentException("VIEW_ADMITTED_BINDING");
        if(d.path("mode").asText().equals("WHOLE")&&(!d.path("original_sha256").equals(d.path("admitted_sha256"))||d.path("original_byte_length").asInt()!=bytes.size()))throw new IllegalArgumentException("VIEW_WHOLE_CUSTODY");
        JsonNode s=d.path("selection");if(!s.path("original_sha256").equals(d.path("original_sha256"))||!s.path("original_byte_length").equals(d.path("original_byte_length"))||!s.path("mode").equals(d.path("mode"))||!s.path("closure").asText("NONE").equals(d.path("closure").asText()))throw new IllegalArgumentException("VIEW_SELECTION_BINDING");
        if(d.path("mode").asText().equals("JS_RANGES")){
            if(s.path("ranges").size()!=d.path("chunks").size())throw new IllegalArgumentException("VIEW_SELECTION_RANGES");
            for(int i=0;i<s.path("ranges").size();i++)if(s.path("ranges").get(i).path("start").asInt()!=d.path("chunks").get(i).path("original_start").asInt()||s.path("ranges").get(i).path("end").asInt()!=d.path("chunks").get(i).path("original_end").asInt())throw new IllegalArgumentException("VIEW_SELECTION_RANGES");
        }
        if(d.path("mode").asText().equals("JSON_MEMBERS")){
            ObjectNode values=Json.obj();Set<String> selected=new HashSet<>();for(JsonNode m:s.path("members"))selected.add(m.asText());
            for(JsonNode c:d.path("chunks"))try{String k=c.path("member").asText();if(!Set.of("type","dependencies").contains(k)||!selected.contains(k)||values.has(k))throw new IllegalArgumentException("VIEW_METADATA_MEMBER");JsonNode member=Json.parse(("{"+new String(Base64.getDecoder().decode(c.path("content_base64").asText()),StandardCharsets.UTF_8)+"}").getBytes(StandardCharsets.UTF_8));if(member.size()!=1||!member.has(k))throw new IllegalArgumentException("VIEW_METADATA_LEXEME");values.set(k,member.path(k));}catch(java.io.IOException e){throw new IllegalArgumentException("VIEW_METADATA_LEXEME",e);}
            if(!Json.canonical(values).equals(d.path("derived_metadata").asText()))throw new IllegalArgumentException("VIEW_METADATA_DERIVATION");
        }
        d.put("view_sha256",hash);return new SourceView(d,bytes.toByteArray(),d.path("derived_metadata").asText());
    }
    SourceDocument document(String id){return SourceDocument.selected(id,admitted,descriptor.path("chunks"));}
    ObjectNode map(String file,String context,String region,Keys keys,SourceDocument source){
        ArrayNode segments=Json.arr();int cursor=0;StringBuilder virtual=new StringBuilder();
        for(JsonNode c:descriptor.path("chunks")){
            if(cursor>0){virtual.append('\n');segments.add(Json.obj("kind","SYNTHETIC","virtual_start_utf16",cursor,"virtual_end_utf16",++cursor,"reason_code","SOURCE_VIEW_SEPARATOR_V1"));}
            int a=c.path("admitted_start_utf16").asInt(),b=c.path("admitted_end_utf16").asInt();String part=source.text().substring(a,b);virtual.append(part);
            segments.add(Json.obj("kind","SOURCE","virtual_start_utf16",cursor,"virtual_end_utf16",cursor+part.length(),"source_span",ProjectionDecoder.spanNode(source.coordinates().spanFromUtf16(file,a,b))));cursor+=part.length();
        }
        if(descriptor.path("closure").asText().equals("FUNCTION_BODY_PREFIX_V1")){virtual.append("\n}");segments.add(Json.obj("kind","SYNTHETIC","virtual_start_utf16",cursor,"virtual_end_utf16",cursor+2,"reason_code","FUNCTION_BODY_PREFIX_V1"));cursor+=2;}
        ObjectNode m=keys.record("source-map","file",file,"context",context,"extractor_binding","source-view-v1:"+descriptor.path("view_sha256").asText(),"virtual_text_sha256",Hashing.sha256Hex(virtual.toString()),"segments_sha256",Keys.hash(segments));
        m.setAll(Json.obj("file_id",file,"context_id",context,"region_ids",Json.arr(region),"extractor_binding","source-view-v1:"+descriptor.path("view_sha256").asText(),"virtual_text",virtual.toString(),"virtual_utf16_length",cursor,"virtual_text_sha256",Hashing.sha256Hex(virtual.toString()),"segments",segments,"synthetic_fact_policy","NEVER_PUBLISH_AS_AUTHORED","requirement_refs",DevelopmentAnalysis.REQ));return m;
    }
}
