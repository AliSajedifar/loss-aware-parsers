package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** Run-local source indexes for finite authored object members; no heap or runtime namespace objects. */
final class ModuleSurfaces {
    static final class Origins {
        final SortedSet<String> values=new TreeSet<>(),namespaces=new TreeSet<>(),uncertainty=new TreeSet<>(),inputs=new TreeSet<>();
        Origins copy(){Origins r=new Origins();r.add(this);return r;}
        boolean add(Origins r){boolean changed=values.addAll(r.values);changed|=namespaces.addAll(r.namespaces);changed|=uncertainty.addAll(r.uncertainty);changed|=inputs.addAll(r.inputs);return changed;}
        Origins input(String id){inputs.add(id);return this;}
        Origins uncertain(String id){uncertainty.add(id);inputs.add(id);return this;}
    }
    static final class ObjectMembers {
        final Map<String,Origins> named=new LinkedHashMap<>();
        final Origins unknown=new Origins();
        Origins get(String name){return named.getOrDefault(name,unknown).copy();}
    }
    final Map<String,JsonNode> references=new HashMap<>(),referencesBySpan=new HashMap<>();
    final Map<String,List<String>> unsafeBindings=new HashMap<>();
    final Map<String,String> exportedObjects=new HashMap<>();
    final Map<String,String> exportedObjectEvidence=new HashMap<>();
    private final Map<String,List<JsonNode>> properties=new HashMap<>();
    private final Map<String,JsonNode> literals=new HashMap<>();
    private final Map<String,ObjectMembers> objects=new HashMap<>();
    ModuleSurfaces(List<? extends JsonNode> payloads) {
        try(var progress=WorkProgress.begin("resolver_module_surfaces",-1)){
        for(JsonNode p:WorkProgress.completedRows(payloads)) {
            for(JsonNode r:WorkProgress.completedRows(p.path("references"))){references.put(r.path("id").asText(),r);referencesBySpan.put(anchor(r,r.path("span")),r);}
            for(JsonNode r:WorkProgress.completedRows(p.path("literals")))literals.put(anchor(r,r.path("span")),r);
            for(JsonNode r:WorkProgress.completedRows(p.path("property_occurrences")))properties.computeIfAbsent(r.path("owner_id").asText(),k->new ArrayList<>()).add(r);
            for(JsonNode e:WorkProgress.completedRows(p.path("evidence"))){String rule=e.path("rule_id").asText();if(rule.equals("MODULE_OBJECT_USE_UNCERTAIN_R11"))for(JsonNode id:WorkProgress.completedRows(e.path("input_ids")))if(id.asText().startsWith("binding:"))unsafeBindings.computeIfAbsent(id.asText(),k->new ArrayList<>()).add(e.path("id").asText());
            if(rule.equals("COMMONJS_OBJECT_BINDING_VALUE_R14")) {
                String binding=null,object=null;for(JsonNode id:WorkProgress.completedRows(e.path("input_ids"))){if(id.asText().startsWith("binding:"))binding=id.asText();if(id.asText().startsWith("object:"))object=id.asText();}
                if(binding==null||object==null)throw new IllegalArgumentException("COMMONJS_OBJECT_VALUE_ANCHORS");
                String previous=exportedObjects.putIfAbsent(binding,object);if(previous!=null&&!previous.equals(object))throw new IllegalArgumentException("COMMONJS_OBJECT_VALUE_CONFLICT");
                exportedObjectEvidence.put(binding,e.path("id").asText());
            }}
        }
        for(List<JsonNode> rows:WorkProgress.completedRows(properties.values()))rows.sort(Comparator.comparingInt(r->r.path("ordinal").asInt()));
        progress.complete();}
    }
    static String anchor(JsonNode row,JsonNode span){return row.path("file_id").asText()+"|"+row.path("context_id").asText()+"|"+span.path("start_original_byte").asText()+"|"+span.path("end_original_byte").asText();}
    JsonNode referenceAt(JsonNode row,JsonNode span){return referencesBySpan.get(anchor(row,span));}
    static String key(JsonNode row){JsonNode v=row.path("key").path("static_value");return v.path("representation").asText().equals("SCALAR_TEXT")?v.path("text").asText():null;}
    ObjectMembers object(String id) {
        if(objects.containsKey(id))return objects.get(id);
        ObjectMembers result=new ObjectMembers();objects.put(id,result);
        for(JsonNode p:WorkProgress.completedRows(properties.getOrDefault(id,List.of()))) {
            String name=key(p),kind=p.path("kind").asText(),pid=p.path("id").asText();
            if(name==null||kind.equals("SPREAD")) {
                result.unknown.uncertain(pid);for(Origins state:WorkProgress.completedRows(result.named.values()))state.uncertain(pid);continue;
            }
            Origins next=new Origins().input(id).input(pid);
            boolean ordinary=Set.of("DATA_PROPERTY","SHORTHAND_PROPERTY","METHOD").contains(kind)&&!p.path("key").path("kind").asText().equals("COMPUTED")&&!(name.equals("__proto__")&&kind.equals("DATA_PROPERTY"));
            if(ordinary) {
                if(p.has("value_entity_id"))next.values.add(p.path("value_entity_id").asText());
                else {
                    JsonNode ref=referenceAt(p,p.path("value_span")),literal=literals.get(anchor(p,p.path("value_span")));
                    if(ref!=null&&ref.path("reference_kind").asText().equals("IDENTIFIER")&&ref.path("resolution").path("status").asText().equals("RESOLVED_LOCAL")){next.values.add(ref.path("resolution").path("target").path("stable_id").asText());next.inputs.add(ref.path("id").asText());}
                    else if(literal!=null)next.values.add(literal.path("id").asText());
                }
            }
            if(!ordinary||next.values.isEmpty())next.uncertain(pid);
            // Final explicit data definitions overwrite earlier duplicates and earlier spreads.
            result.named.put(name,next);
        }
        return result;
    }
}
