package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** RC1 local execution joins; source expectations remain independent test inputs. */
final class ExecutionValidation {
    private ExecutionValidation() {}
    static void require(boolean yes,String code){if(!yes)throw new IllegalArgumentException(code);}
    static ExactNodeIndex index(JsonNode rows,String key){ExactNodeIndex m=new ExactNodeIndex();for(JsonNode r:rows)require(m.put(r.path(key).asText(),r)==null,"DUPLICATE_EXECUTION_DETAIL");return m;}
    static long start(JsonNode n){return n.path("span").path("start_original_byte").asLong();}
    static long end(JsonNode n){return n.path("span").path("end_original_byte").asLong();}
    /** Constructed once per validation invocation, including validation of mutations. */
    static final class Indexes implements AutoCloseable {
        final Map<String,JsonNode> definitions;final ExactNodeIndex fields,execs;
        final Map<String,Set<String>> hazards=new HashMap<>();
        final Map<String,List<JsonNode>> privateDeclarations=new HashMap<>();
        final Map<JsonNode,List<JsonNode>> entitiesByFile=new HashMap<>(),sitesByFile=new HashMap<>(),fieldMirrors=new HashMap<>();
        Indexes(JsonNode bundle,Map<String,JsonNode> definitions) {
            this.definitions=definitions;fields=index(bundle.path("fields"),"entity_id");execs=index(bundle.path("executables"),"entity_id");
            for(JsonNode evidence:definitions.values())if(Set.of("WITH_ENVIRONMENT_R7","DIRECT_EVAL_CANDIDATE_R7").contains(evidence.path("rule_id").asText()))
                for(JsonNode input:evidence.path("input_ids"))hazards.computeIfAbsent(input.asText(),k->new HashSet<>()).add(evidence.path("rule_id").asText());
            for(Map<String,JsonNode> rows:List.of(fields,execs))for(JsonNode d:rows.values())if(d.path("key").path("kind").asText().equals("PRIVATE"))privateDeclarations.computeIfAbsent(d.path("owner_id").asText(),k->new NodeHandles()).add(d);
            for(JsonNode e:bundle.path("entities"))entitiesByFile.computeIfAbsent(e.path("file_id"),k->new NodeHandles()).add(e);
            for(JsonNode site:bundle.path("invocation_sites"))sitesByFile.computeIfAbsent(site.path("file_id"),k->new NodeHandles()).add(site);
            for(JsonNode relation:bundle.path("relations"))if(relation.path("kind").asText().equals("DECLARES_FIELD"))fieldMirrors.computeIfAbsent(relation.path("source_occurrence_id"),k->new NodeHandles()).add(relation);
            for(JsonNode method:execs.values())if(method.has("home_object_kind")) {
                JsonNode holder=definitions.get(method.path("owner_id").asText());String expected=holder.path("kind").asText().equals("OBJECT")?"OBJECT_LITERAL":method.path("static").asBoolean()?"CLASS_CONSTRUCTOR":"CLASS_PROTOTYPE";
                require(method.path("home_object_kind").asText().equals(expected),"METHOD_STATIC_HOME");
            }
        }
        public void close(){fields.close();execs.close();hazards.clear();
            for(var group:List.of(privateDeclarations,entitiesByFile,sitesByFile,fieldMirrors)){for(var rows:group.values())((NodeHandles)rows).close();group.clear();}
        }
    }
    static void validate(JsonNode bundle,JsonNode p,Map<String,JsonNode> entities,Indexes shared) {
        try(var scopes=index(p.path("scopes"),"entity_id");var bindings=index(p.path("bindings"),"entity_id");var props=index(p.path("property_occurrences"),"id");var refs=index(p.path("references"),"id");var declarations=new ExactNodeIndex()){
        var fields=shared.fields;var execs=shared.execs;
        var definitions=shared.definitions;
        for(JsonNode d:p.path("declarations"))if(!d.path("kind").asText().equals("BINDING_DECLARATION"))require(declarations.put(d.path("base_entity_id").asText(),d)==null,"DUPLICATE_AUTHORED_DETAIL");
        for(JsonNode scope:scopes.values()) {
            Set<String> seen=new HashSet<>();JsonNode s=scope;
            while(s!=null){require(seen.add(s.path("entity_id").asText()),"LEXICAL_SCOPE_CYCLE");s=scopes.get(s.path("parent_scope_id").asText());}
            for(JsonNode id:scope.path("binding_ids"))require(bindings.containsKey(id.asText())&&bindings.get(id.asText()).path("scope_id").equals(scope.path("entity_id")),"SCOPE_BINDING_JOIN");
            Set<String> hazards=shared.hazards.getOrDefault(scope.path("entity_id").asText(),Set.of());
            boolean with=hazards.contains("WITH_ENVIRONMENT_R7"),eval=hazards.contains("DIRECT_EVAL_CANDIDATE_R7");
            require(scope.path("dynamic_binding_hazard").asText().equals(with&&eval?"MULTIPLE":with?"WITH":eval?"DIRECT_EVAL":"NONE"),"DYNAMIC_HAZARD_EVIDENCE");
        }
        for(JsonNode e:shared.entitiesByFile.getOrDefault(p.path("source_file_id"),List.of())) {
            String kind=e.path("kind").asText(),id=e.path("id").asText();JsonNode owner=entities.get(e.path("owner_id").asText());
            if(kind.equals("FIELD")) {
                JsonNode f=fields.get(id),d=declarations.get(id);require(f!=null&&d!=null&&d.path("kind").asText().equals("FIELD_DETAIL"),"FIELD_DETAIL_REQUIRED");
                require(f.path("owner_id").equals(e.path("owner_id"))&&d.path("owner_id").equals(e.path("owner_id"))&&f.path("declaration_span").equals(e.path("span"))&&f.path("exact_source_slice").equals(e.path("exact_source_slice")),"FIELD_OWNER_SOURCE");
                require(f.path("private").asBoolean()==f.path("key").path("kind").asText().equals("PRIVATE"),"FIELD_PRIVATE_CONTEXT");
                require(f.has("initializer_id")==d.has("initializer_span"),"FIELD_INITIALIZER_REQUIREDNESS");
                if(f.has("initializer_id")){JsonNode init=entities.get(f.path("initializer_id").asText());require(init!=null&&init.path("kind").asText().equals("INITIALIZER")&&init.path("owner_id").equals(e.path("id"))&&init.path("span").equals(d.path("initializer_span")),"FIELD_INITIALIZER_OWNER");}
                int mirrors=0;for(JsonNode relation:shared.fieldMirrors.getOrDefault(d.path("id"),List.of())){require(relation.path("source_id").equals(e.path("owner_id"))&&relation.path("target_reference").path("stable_id").equals(e.path("id")),"FIELD_DECLARATION_MIRROR");mirrors++;}require(mirrors==1,"FIELD_DECLARATION_MIRROR_REQUIRED");
            }
            if(kind.equals("INITIALIZER")) {
                JsonNode d=declarations.get(id);require(d!=null&&d.path("kind").asText().equals("INITIALIZER_DETAIL")&&d.path("owner_id").equals(e.path("owner_id"))&&d.path("initializer_span").equals(e.path("span")),"INITIALIZER_DETAIL_REQUIRED");
                require(owner!=null&&Set.of("FIELD","CLASS","PARAMETER").contains(owner.path("kind").asText()),"INITIALIZER_OWNER_KIND");
                require(scopes.values().stream().filter(s->s.path("scope_kind").asText().equals("INITIALIZER")&&s.path("execution_owner_id").equals(e.path("id"))).count()==1,"INITIALIZER_SCOPE_REQUIRED");
            }
            if(e.path("origin").asText().equals("LANGUAGE_IMPLICIT")) {
                JsonNode b=bindings.get(id),anchor=entities.get(e.path("implicit_anchor_id").asText());
                require(kind.equals("BINDING")&&b!=null&&anchor!=null&&!e.has("span")&&!e.has("name")&&b.path("declaration_ids").isEmpty()&&!declarations.containsKey(id),"IMPLICIT_ENVIRONMENT_SOURCE");
                require(b.path("binding_kind").asText().equals("LANGUAGE_IMPLICIT")&&b.path("scope_id").equals(e.path("owner_id")),"IMPLICIT_ENVIRONMENT_OWNER");
                String rule=switch(b.path("identifier").asText()){case "this"->"THIS_ENVIRONMENT_R7";case "arguments"->"ARGUMENTS_ENVIRONMENT_R7";case "super"->"SUPER_HOME_ENVIRONMENT_R7";default->"INVALID";};
                require(e.path("implicit_reason_code").asText().equals(rule),"IMPLICIT_ENVIRONMENT_RULE");
            }
        }
        for(JsonNode site:shared.sitesByFile.getOrDefault(p.path("source_file_id"),List.of())) {
            JsonNode scope=scopes.get(site.path("enclosing_scope_id").asText());require(scope!=null&&scope.path("execution_owner_id").equals(site.path("caller_id")),"CALLER_EXECUTION_SCOPE");
        }
        Set<String> grouped=new HashSet<>(),members=new HashSet<>();
        for(JsonNode sequence:p.path("ordered_sequences"))if(!sequence.path("kind").asText().equals("ARRAY_ELEMENTS")) {
            int ordinal=0;long previous=-1;String owner="";
            for(JsonNode member:sequence.path("member_ids")) {
                JsonNode property=props.get(member.asText()),item=property==null?entities.get(member.asText()):property;
                require(item!=null&&members.add(member.asText()),"MEMBER_SEQUENCE_JOIN");
                require(start(item)>=start(sequence)&&end(item)<=end(sequence)&&start(item)>=previous,"MEMBER_SEQUENCE_SOURCE_ORDER");previous=start(item);
                if(property==null)require(sequence.path("kind").asText().equals("CLASS_MEMBERS")&&item.path("kind").asText().equals("INITIALIZER")&&entities.get(item.path("owner_id").asText()).path("kind").asText().equals("CLASS"),"STATIC_BLOCK_SEQUENCE_MEMBER");
                else {
                    require(property.path("ordinal").asInt()==ordinal,"MEMBER_SEQUENCE_ORDINAL");
                    if(fields.containsKey(property.path("value_entity_id").asText())){JsonNode f=fields.get(property.path("value_entity_id").asText());require(f.path("source_order_ordinal").asInt()==ordinal&&f.path("owner_id").equals(property.path("owner_id"))&&f.path("key").equals(property.path("key")),"CLASS_FIELD_SEQUENCE_JOIN");}
                }
                String next=item.path("owner_id").asText();require(owner.isEmpty()||owner.equals(next),"CROSS_EXECUTION_MEMBERS");owner=next;ordinal++;
                if(sequence.path("kind").asText().equals("MEMBER_WRITES"))require(property!=null&&scopes.get(property.path("enclosing_scope_id").asText()).path("execution_owner_id").asText().equals(owner),"MEMBER_WRITE_EXECUTION_OWNER");
            }
            if(sequence.path("kind").asText().equals("MEMBER_WRITES"))require(!owner.isEmpty()&&grouped.add(owner),"SPLIT_MEMBER_WRITES");
        }
        require(members.containsAll(props.keySet()),"MISSING_PROPERTY_SEQUENCE_MEMBER");
        for(JsonNode r:refs.values()) {
            if(r.path("reference_kind").asText().equals("PRIVATE_MEMBER"))validatePrivate(r,p,scopes,entities,shared);
            if(r.path("availability").asText().equals("DYNAMIC_ENVIRONMENT"))require(!r.path("resolution").path("candidate_completeness").asText().equals("COMPLETE")&&!r.path("resolution").has("target"),"FALSELY_SAFE_DYNAMIC_ENVIRONMENT");
            JsonNode target=entities.get(r.path("resolution").path("target").path("stable_id").asText());
            if(r.path("reference_kind").asText().equals("IDENTIFIER")&&target!=null) {
                String declared=bindings.get(target.path("id").asText()).path("scope_id").asText();
                for(String s=r.path("enclosing_scope_id").asText();!s.equals(declared)&&scopes.containsKey(s);s=scopes.get(s).path("parent_scope_id").asText()) {
                    String hazard=scopes.get(s).path("dynamic_binding_hazard").asText();require(!Set.of("WITH","MULTIPLE").contains(hazard)&&!(hazard.equals("DIRECT_EVAL")&&!scopes.get(s).path("strictness").asText().equals("STRICT")),"CLOSED_TARGET_THROUGH_DYNAMIC_SCOPE");
                }
            }
            if(target!=null&&target.path("origin").asText().equals("LANGUAGE_IMPLICIT")) {
                String name=bindings.get(target.path("id").asText()).path("identifier").asText(),expected=environment(r.path("enclosing_scope_id").asText(),name,scopes,bindings,entities,execs);
                require(target.path("id").asText().equals(expected),"WRONG_LEXICAL_ENVIRONMENT");
            }
        }
        for(JsonNode m:p.path("module_occurrences"))if(m.path("kind").asText().equals("REQUIRE_CALL")) {
            JsonNode site=definitions.get(m.path("base_invocation_site_id").asText());
            JsonNode ref=site==null?null:refs.get(site.path("callee_binding_reference_id").asText());
            if(ref!=null&&ref.path("availability").asText().equals("DYNAMIC_ENVIRONMENT")) {
                requireQualified(m.path("loader_resolution"));requireQualified(m.path("module_resolution"));
            }
        }
        for(JsonNode relation:p.path("structural_relations"))for(JsonNode ref:refs.values())if(ref.path("span").equals(relation.path("span"))&&ref.path("availability").asText().equals("DYNAMIC_ENVIRONMENT"))requireQualified(relation.path("resolution"));
        for(JsonNode c:p.path("captures")) {
            require(execs.containsKey(c.path("capturing_executable_id").asText()),"CAPTURING_EXECUTABLE_KIND");
            Set<String> crossed=new LinkedHashSet<>();JsonNode binding=bindings.get(c.path("binding_id").asText());require(binding!=null,"CAPTURE_BINDING");
            for(JsonNode rid:c.path("reference_ids")){JsonNode r=refs.get(rid.asText());require(r!=null&&r.path("resolution").path("target").path("stable_id").equals(c.path("binding_id")),"CAPTURE_REFERENCE_TARGET");String s=r.path("enclosing_scope_id").asText();while(!s.equals(binding.path("scope_id").asText())){require(scopes.containsKey(s),"CAPTURE_SCOPE_PATH");crossed.add(s);s=scopes.get(s).path("parent_scope_id").asText();}}
            require(new ArrayList<>(crossed).equals(NativeFinalization.strings(c.path("crossed_scope_ids"))),"CAPTURE_SCOPE_PATH_ORDER");
            if(binding.path("binding_kind").asText().equals("LANGUAGE_IMPLICIT"))require(c.path("capture_kind").asText().equals("LEXICAL_"+binding.path("identifier").asText().toUpperCase(Locale.ROOT)),"CAPTURE_ENVIRONMENT_KIND");
        }
    }
    }
    static void requireQualified(JsonNode resolution) {
        require(Set.of("UNRESOLVED","RECOVERED_PARTIAL").contains(resolution.path("status").asText())&&!resolution.has("target")&&!resolution.path("candidate_completeness").asText().equals("COMPLETE")&&resolution.path("cause_code").asText().equals("DYNAMIC_ENVIRONMENT_TARGET_UNKNOWN"),"FALSELY_TRUSTED_DYNAMIC_JOIN");
    }
    static void validatePrivate(JsonNode ref,JsonNode payload,Map<String,JsonNode> scopes,Map<String,JsonNode> entities,Indexes shared) {
        String expected="";List<JsonNode> declarations=List.of();
        for(String s=ref.path("enclosing_scope_id").asText();scopes.containsKey(s);s=scopes.get(s).path("parent_scope_id").asText())if(scopes.get(s).path("scope_kind").asText().equals("CLASS")) {
            String cls=entities.get(s).path("owner_id").asText();boolean heritage=false;
            for(JsonNode h:payload.path("structural_relations"))if(h.path("source_entity_id").asText().equals(cls)&&start(ref)>=start(h)&&end(ref)<=end(h))heritage=true;
            if(heritage)continue;
            List<JsonNode> matching=new ArrayList<>();for(JsonNode d:shared.privateDeclarations.getOrDefault(cls,List.of()))if(privateName(d.path("key")).equals(privateName(ref.path("key"))))matching.add(d);
            if(!matching.isEmpty()){expected=cls;declarations=matching;break;}
        }
        int claims=0;
        for(JsonNode eid:ref.path("resolution").path("evidence_refs")) {
            JsonNode evidence=shared.definitions.get(eid.asText());if(evidence==null||!evidence.path("rule_id").asText().equals("PRIVATE_CLASS_CONTEXT_R7"))continue;
            claims++;Set<String> inputs=new HashSet<>(NativeFinalization.strings(evidence.path("input_ids")));
            require(!expected.isEmpty()&&inputs.contains(expected),"PRIVATE_DECLARATION_CONTEXT");
            for(JsonNode d:declarations)require(inputs.contains(d.path("entity_id").asText()),"PRIVATE_DECLARATION_ANCHOR");
            for(String input:inputs)if(entities.containsKey(input)&&entities.get(input).path("kind").asText().equals("CLASS"))require(input.equals(expected),"PRIVATE_DECLARATION_CONTEXT");
        }
        require(expected.isEmpty()?claims==0:claims==1,"PRIVATE_CONTEXT_EVIDENCE_REQUIRED");
    }
    static String privateName(JsonNode key) {
        // Compare Babel-admitted private identifier spellings without changing source bytes.
        var matcher=java.util.regex.Pattern.compile("\\\\u(?:\\{([0-9a-fA-F]+)\\}|([0-9a-fA-F]{4}))").matcher(key.path("exact_source_slice").asText());
        StringBuilder name=new StringBuilder();
        while(matcher.find())matcher.appendReplacement(name,java.util.regex.Matcher.quoteReplacement(new String(Character.toChars(Integer.parseInt(matcher.group(1)==null?matcher.group(2):matcher.group(1),16)))));
        matcher.appendTail(name);return name.toString();
    }
    static String environment(String scope,String name,Map<String,JsonNode> scopes,Map<String,JsonNode> bindings,Map<String,JsonNode> entities,Map<String,JsonNode> execs) {
        for(String s=scope;scopes.containsKey(s);s=scopes.get(s).path("parent_scope_id").asText()) {
            JsonNode row=scopes.get(s);String owner=row.path("execution_owner_id").asText();
            for(JsonNode b:bindings.values())if(b.path("binding_kind").asText().equals("LANGUAGE_IMPLICIT")&&b.path("identifier").asText().equals(name)&&entities.get(b.path("entity_id").asText()).path("implicit_anchor_id").asText().equals(owner))return b.path("entity_id").asText();
            if(execs.containsKey(owner)&&!execs.get(owner).path("executable_kind").asText().equals("ARROW_FUNCTION"))return "";
        }
        return "";
    }
}
