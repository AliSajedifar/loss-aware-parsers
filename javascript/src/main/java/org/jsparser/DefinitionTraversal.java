package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.jsparser.common.Hashing;

/** Definition projection used only AFTER successful full schema validation.
 * Plans describe schema roles, never graph nodes or validation verdicts. Unknown/open
 * roles fall back to the original recursive walk. Every definition occurrence is
 * visited, even when two positions share a physical container or a public ID.
 */
final class DefinitionTraversal {
    private static final Set<String> IDS=Set.of("id","diagnostic_id","analysis_id");
    private static final Plan EMPTY=new Plan(false,false,Map.of(),null);
    private static final Plan FULL=new Plan(true,true,Map.of(),null);
    private record Plan(boolean full,boolean own,Map<String,Plan> fields,Plan items) {}

    private static final class Compiler {
        final JsonNode defs;
        final IdentityHashMap<JsonNode,Plan> plans=new IdentityHashMap<>();
        Compiler(JsonNode schema){defs=schema.path("$defs");}
        Plan compile(JsonNode s){
            Plan prior=plans.get(s);if(prior!=null)return prior;
            // Recursive/unsupported schemas stay conservative; this is not a schema validator.
            plans.put(s,FULL);Plan result=build(s);plans.put(s,result);return result;
        }
        Plan build(JsonNode s){
            if(s.has("$ref")){
                String ref=s.path("$ref").asText();
                if(!ref.startsWith("#/$defs/")||ref.substring(8).contains("/"))return FULL;
                JsonNode target=defs.get(ref.substring(8));return target==null?FULL:compile(target);
            }
            String type=s.path("type").asText();
            if(Set.of("string","integer","number","boolean","null").contains(type))return EMPTY;
            if(type.equals("array")){
                if(!s.has("items")||s.has("prefixItems"))return FULL;
                Plan items=compile(s.path("items"));return items==EMPTY?EMPTY:new Plan(false,false,Map.of(),items);
            }
            if(type.equals("object")){
                // Open dictionaries can contain any of the three definition field names.
                if(!s.path("additionalProperties").isBoolean()||s.path("additionalProperties").asBoolean()||s.has("patternProperties"))return FULL;
                Map<String,Plan> fields=new LinkedHashMap<>();boolean own=false;
                for(var field:s.path("properties").properties()){
                    own|=IDS.contains(field.getKey());Plan child=compile(field.getValue());
                    if(child!=EMPTY)fields.put(field.getKey(),child);
                }
                return !own&&fields.isEmpty()?EMPTY:new Plan(false,own,fields,null);
            }
            if(s.has("oneOf")||s.has("anyOf")){
                Plan result=EMPTY;
                for(JsonNode branch:s.path(s.has("oneOf")?"oneOf":"anyOf"))result=union(result,compile(branch));
                return result;
            }
            return FULL;
        }
    }
    private static Plan union(Plan a,Plan b){
        if(a==FULL||b==FULL)return FULL;if(a==EMPTY)return b;if(b==EMPTY)return a;
        Map<String,Plan> fields=new LinkedHashMap<>(a.fields);
        b.fields.forEach((key,value)->fields.merge(key,value,DefinitionTraversal::union));
        Plan items=a.items==null?b.items:b.items==null?a.items:union(a.items,b.items);
        return new Plan(false,a.own||b.own,fields,items);
    }
    static final class Counts {
        long containers,unique,repeated,definitions,hashes,bypassedFields,fullFallbackContainers;
        final GraphWalk.Seen seen;
        Counts(boolean telemetry){seen=telemetry?new GraphWalk.Seen():null;}
        ObjectNode json(){
            ObjectNode out=JsonNodeFactory.instance.objectNode();
            out.put("visited_container_occurrences",containers).put("unique_visited_containers",unique)
                .put("repeated_visited_containers",repeated).put("unique_counts_enabled",seen!=null)
                .put("definition_occurrences_checked",definitions).put("semantic_hashes_checked",hashes)
                .put("bypassed_immediate_field_values",bypassedFields).put("full_fallback_containers",fullFallbackContainers)
                .put("reuse_count",0).put("skip_reason","Schema-proven definition-free roles after full schema success; bypassed values include scalars, not a count of skipped subtrees")
                .put("verdict_cache","NONE; plans and telemetry are invocation-local");
            return out;
        }
    }
    static Counts collect(JsonNode root,JsonNode validatedSchema,Map<String,JsonNode> ids,boolean telemetry){
        Counts counts=new Counts(telemetry);
        walk(root,new Compiler(validatedSchema).compile(validatedSchema),ids,counts);
        return counts;
    }
    private static void walk(JsonNode n,Plan plan,Map<String,JsonNode> ids,Counts counts){
        if(plan==EMPTY||!n.isContainerNode())return;
        counts.containers++;if(plan.full)counts.fullFallbackContainers++;
        if(counts.seen!=null){if(counts.seen.add(n))counts.unique++;else counts.repeated++;}
        if(n.isObject()){
            String id=n.has("id")?n.path("id").asText():n.has("diagnostic_id")?n.path("diagnostic_id").asText():n.has("analysis_id")?n.path("analysis_id").asText():null;
            if(id!=null){
                counts.definitions++;
                if(ids.putIfAbsent(id,n)!=null)throw new IllegalArgumentException("DUPLICATE_PUBLIC_ID:"+id);
                if(n.has("semantic_key")){
                    counts.hashes++;String expected=id.substring(0,id.indexOf(':')+1)+Hashing.sha256Hex("identity-scheme=javascript-id-v1-rc1\n"+n.path("semantic_key").asText());
                    if(!id.equals(expected))throw new IllegalArgumentException("ID_HASH");
                }
            }
        }
        if(plan.full){for(JsonNode child:n)walk(child,FULL,ids,counts);}
        else if(n.isArray()){
            if(plan.items!=null)for(JsonNode child:n)walk(child,plan.items,ids,counts);
        }else{
            int visited=0;
            for(var field:plan.fields.entrySet()){
                JsonNode child=n.get(field.getKey());if(child!=null){visited++;walk(child,field.getValue(),ids,counts);}
            }
            counts.bypassedFields+=n.size()-visited;
        }
        WorkProgress.unit();
    }
}
