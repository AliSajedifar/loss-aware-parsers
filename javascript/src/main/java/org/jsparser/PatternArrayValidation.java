package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** Conditional RC1 invariants that its intentionally permissive schema cannot express. */
final class PatternArrayValidation {
    private PatternArrayValidation() {}
    static ExactNodeIndex entitySpans(Collection<JsonNode> entities) {ExactNodeIndex spans=new ExactNodeIndex();for(JsonNode entity:entities)spans.addKey(spanKey(entity));return spans;}
    static void validate(JsonNode payload,Map<String,JsonNode> entities,Set<String> entitySpans) {
        try(ExactNodeIndex patterns=index(payload,"patterns");ExactNodeIndex refs=index(payload,"references");ExactNodeIndex elements=index(payload,"array_elements");ExactNodeIndex sequences=index(payload,"ordered_sequences");ExactNodeIndex candidates=new ExactNodeIndex();ExactNodeIndex arrayBySpan=new ExactNodeIndex()){
        for(JsonNode c:payload.path("native_candidate_universe"))for(JsonNode id:c.path("output_fact_ids"))candidates.put(id.asText(),c);
        Set<String> used=new HashSet<>();
        for(JsonNode sequence:sequences.values())if(sequence.path("kind").asText().equals("ARRAY_ELEMENTS")) {
            require(arrayBySpan.put(spanKey(sequence),sequence)==null,"DUPLICATE_ARRAY_SEQUENCE");
            long end=start(sequence);int ordinal=0;
            JsonNode sc=candidates.get(sequence.path("id").asText());require(sc!=null,"ARRAY_SEQUENCE_OBLIGATION");
            for(JsonNode member:sequence.path("member_ids")) {
                JsonNode e=elements.get(member.asText());require(e!=null&&used.add(member.asText()),"ARRAY_SEQUENCE_MEMBERSHIP");same(sequence,e);contains(sequence,e);
                require(e.path("sequence_id").equals(sequence.path("id"))&&e.path("ordinal").asInt()==ordinal++&&start(e)>=end,"ARRAY_SEQUENCE_ORDER");end=end(e);
                JsonNode ec=candidates.get(member.asText());require(ec!=null&&sc.path("owner_id").equals(ec.path("owner_id")),"ARRAY_ELEMENT_OWNER");
                String kind=e.path("kind").asText(),text=e.path("exact_source_slice").asText();
                require(kind.equals("ELISION")==text.equals(","),"ARRAY_ELISION_KIND");
                require(kind.equals("SPREAD")==text.startsWith("..."),"ARRAY_SPREAD_KIND");
                if(kind.equals("ELISION")) {
                    require(!e.has("value_entity_id")&&end(e)==start(e)+1,"ELISION_HAS_VALUE");
                    for(JsonNode r:refs.values())require(!spanKey(r).equals(spanKey(e)),"ELISION_HAS_REFERENCE");
                    require(!entitySpans.contains(spanKey(e)),"ELISION_HAS_ENTITY");
                }
            }
        }
        require(used.size()==elements.size(),"ORPHAN_ARRAY_ELEMENT");
        for(JsonNode p:patterns.values()) {
            String kind=p.path("kind").asText(),mode=p.path("mode").asText();boolean identifier=kind.equals("IDENTIFIER"),member=kind.equals("MEMBER_TARGET"),target=kind.equals("ASSIGNMENT")||kind.equals("REST"),container=kind.equals("OBJECT")||kind.equals("ARRAY");
            require(p.has("binding_id")== (identifier&&mode.equals("DECLARE")),"PATTERN_BINDING_ROLE");
            require(p.has("reference_id")== ((identifier||member)&&mode.equals("ASSIGN")),"PATTERN_REFERENCE_ROLE");
            require(!member||mode.equals("ASSIGN"),"MEMBER_TARGET_DECLARE");
            require(p.has("target_pattern_id")==target&&p.has("default_span")==kind.equals("ASSIGNMENT"),"PATTERN_TARGET_REQUIREDNESS");
            require(container||p.path("members").isEmpty(),"LEAF_PATTERN_MEMBERS");
            if(p.has("binding_id")) {
                JsonNode binding=entities.get(p.path("binding_id").asText());require(binding!=null&&binding.path("kind").asText().equals("BINDING"),"PATTERN_BINDING_KIND");same(p,binding);
                require(identifierSpellingMatches(p.path("exact_source_slice").asText(),binding.path("name").asText()),"PATTERN_BINDING_NAME");
                JsonNode pc=candidates.get(p.path("id").asText());require(pc!=null&&pc.path("owner_id").equals(binding.path("owner_id")),"PATTERN_BINDING_OWNER");
                boolean declared=false;for(JsonNode d:payload.path("declarations"))if(d.path("kind").asText().equals("BINDING_DECLARATION")&&d.path("pattern_id").equals(p.path("id"))&&d.path("binding_id").equals(p.path("binding_id"))&&d.path("base_entity_id").equals(p.path("binding_id"))&&d.path("span").equals(p.path("span"))&&d.path("name_span").equals(p.path("span"))&&d.path("exact_name_slice").equals(p.path("exact_source_slice"))&&d.path("owner_id").equals(binding.path("owner_id"))&&d.path("enclosing_scope_id").equals(binding.path("owner_id")))declared=true;
                require(declared,"PATTERN_DECLARATION_OCCURRENCE");
            }
            if(p.has("reference_id")) {
                JsonNode r=refs.get(p.path("reference_id").asText());require(r!=null,"PATTERN_REFERENCE_KIND");same(p,r);
                require(r.path("span").equals(p.path("span"))&&Set.of("WRITE","READ_WRITE").contains(r.path("access").asText())&&r.path("reference_kind").asText().equals(member?r.path("key").path("kind").asText().equals("PRIVATE")?"PRIVATE_MEMBER":"MEMBER":"IDENTIFIER"),"PATTERN_REFERENCE_ROLE");
                JsonNode pc=candidates.get(p.path("id").asText());require(pc!=null&&pc.path("owner_id").equals(r.path("owner_id")),"PATTERN_REFERENCE_OWNER");
            }
            if(target) {
                JsonNode child=child(patterns,p,p.path("target_pattern_id"));
                require(!child.path("id").equals(p.path("id")),"PATTERN_CYCLE");
                if(kind.equals("ASSIGNMENT")) {JsonNode d=p.path("default_span");require(d.path("file_id").equals(p.path("file_id"))&&d.path("start_original_byte").asLong()>=end(child)&&d.path("end_original_byte").asLong()<=end(p),"PATTERN_DEFAULT_SPAN");}
            }
            int ordinal=0;long previous=start(p);Set<String> nested=new HashSet<>();
            JsonNode array=kind.equals("ARRAY")?arrayBySpan.get(spanKey(p)):null;
            if(kind.equals("ARRAY"))require(array!=null&&array.path("member_ids").size()==p.path("members").size(),"PATTERN_ARRAY_SEQUENCE");
            for(JsonNode m:p.path("members")) {
                String mk=m.path("kind").asText();require(m.path("ordinal").asInt()==ordinal,"PATTERN_MEMBER_ORDER");
                require(kind.equals("OBJECT")?Set.of("PROPERTY","REST").contains(mk):Set.of("ELEMENT","REST","ELISION").contains(mk),"PATTERN_MEMBER_KIND");
                require(m.has("key")==mk.equals("PROPERTY")&&m.has("pattern_id")!=mk.equals("ELISION"),"PATTERN_MEMBER_REQUIREDNESS");
                JsonNode c=null;if(m.has("pattern_id")){c=child(patterns,p,m.path("pattern_id"));require(nested.add(c.path("id").asText())&&start(c)>=previous,"PATTERN_MEMBER_ORDER");previous=end(c);require(mk.equals("REST")==c.path("kind").asText().equals("REST"),"PATTERN_REST_MEMBER");}
                if(mk.equals("PROPERTY")){JsonNode key=m.path("key");require(key.has("span")&&key.path("span").path("file_id").equals(p.path("file_id"))&&key.path("span").path("start_original_byte").asLong()>=start(p)&&key.path("span").path("end_original_byte").asLong()<=end(p),"PATTERN_PROPERTY_KEY");}
                if(array!=null){JsonNode e=elements.get(array.path("member_ids").get(ordinal).asText());require(mk.equals("ELISION")?e.path("kind").asText().equals("ELISION"):e.path("span").equals(c.path("span")),"PATTERN_ARRAY_SLOT");}
                ordinal++;
            }
        }
        Set<String> done=new HashSet<>();for(String id:patterns.keySet())acyclic(id,patterns,new HashSet<>(),done);
        for(JsonNode d:payload.path("declarations"))if(Set.of("PARAMETER_DETAIL","BINDING_DECLARATION").contains(d.path("kind").asText())) {
            JsonNode p=patterns.get(d.path("pattern_id").asText());require(p!=null&&p.path("mode").asText().equals("DECLARE"),"DECLARATION_PATTERN_REQUIRED");same(d,p);
            require(d.path("span").equals(p.path("span")),"DECLARATION_PATTERN_SPAN");
            if(d.path("kind").asText().equals("PARAMETER_DETAIL"))require(d.has("parameter_default_span")==p.path("kind").asText().equals("ASSIGNMENT")&&(!d.has("parameter_default_span")||d.path("parameter_default_span").equals(p.path("default_span"))),"PARAMETER_DEFAULT_LINK");
        }
    }
    }
    /** Relate a source-verified, Babel-admitted identifier to its semantic name.
     * Only identifier Unicode-escape spellings are decoded, never string escapes
     * or Unicode normalization. Grammar admission remains the pinned frontend's
     * responsibility; declaration/source/owner evidence is checked at the call site.
     */
    private static boolean identifierSpellingMatches(String spelling,String name) {
        int at=0,semantic=0;
        while(at<spelling.length()) {
            int codePoint=spelling.codePointAt(at);at+=Character.charCount(codePoint);
            if(codePoint=='\\') {
                if(at>=spelling.length()||spelling.charAt(at++)!='u')return false;
                boolean braced=at<spelling.length()&&spelling.charAt(at)=='{';if(braced)at++;
                int digits=0;codePoint=0;
                while(at<spelling.length()&&(braced?spelling.charAt(at)!='}':digits<4)) {
                    char ch=spelling.charAt(at++);int digit=ch>='0'&&ch<='9'?ch-'0':ch>='a'&&ch<='f'?ch-'a'+10:ch>='A'&&ch<='F'?ch-'A'+10:-1;
                    if(digit<0||codePoint>(0x10ffff-digit)/16)return false;
                    codePoint=codePoint*16+digit;digits++;
                }
                if(braced){if(digits==0||at>=spelling.length()||spelling.charAt(at++)!='}')return false;}
                else if(digits!=4)return false;
            }
            if(codePoint>=0xd800&&codePoint<=0xdfff||semantic>=name.length()||name.codePointAt(semantic)!=codePoint)return false;
            semantic+=Character.charCount(codePoint);
        }
        return semantic==name.length()&&semantic>0;
    }
    private static ExactNodeIndex index(JsonNode p,String name){ExactNodeIndex result=new ExactNodeIndex();for(JsonNode row:p.path(name))require(result.put(row.path("id").asText(),row)==null,"DUPLICATE_"+name);return result;}
    private static JsonNode child(Map<String,JsonNode> patterns,JsonNode parent,JsonNode id){JsonNode c=patterns.get(id.asText());require(c!=null,"MISSING_NESTED_PATTERN");same(parent,c);contains(parent,c);require(parent.path("mode").equals(c.path("mode")),"NESTED_PATTERN_MODE");return c;}
    private static void acyclic(String id,Map<String,JsonNode> patterns,Set<String> active,Set<String> done){if(done.contains(id))return;require(active.add(id),"PATTERN_CYCLE");JsonNode p=patterns.get(id);if(p.has("target_pattern_id"))acyclic(p.path("target_pattern_id").asText(),patterns,active,done);for(JsonNode m:p.path("members"))if(m.has("pattern_id"))acyclic(m.path("pattern_id").asText(),patterns,active,done);active.remove(id);done.add(id);}
    private static void same(JsonNode a,JsonNode b){for(String f:List.of("file_id","context_id","region_id"))require(a.path(f).equals(b.path(f)),"PATTERN_ARRAY_SOURCE_CONTEXT");}
    private static long start(JsonNode n){return n.path("span").path("start_original_byte").asLong();}
    private static long end(JsonNode n){return n.path("span").path("end_original_byte").asLong();}
    private static String spanKey(JsonNode n){return n.path("file_id").asText()+"|"+n.path("context_id").asText()+"|"+n.path("region_id").asText()+"|"+start(n)+"|"+end(n);}
    private static void contains(JsonNode a,JsonNode b){require(start(a)<=start(b)&&end(a)>=end(b),"PATTERN_ARRAY_CONTAINMENT");}
    private static void require(boolean ok,String code){if(!ok)throw new IllegalArgumentException(code);}
}
