package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.Path;
import java.util.*;
import org.jsparser.identity.Keys;
import org.jsparser.ModuleSurfaces.Origins;

/** Bounded static declaration and exact relative-file questions; runtime dispatch stays separate. */
public final class NativeResolver {
    private final ObjectNode bundle,catalog;
    private final List<ObjectNode> payloads;
    private final Keys keys;
    private final ProjectInventory inventory;
    private final Map<String,JsonNode> entities=new HashMap<>(),bindings=new HashMap<>(),modules=new TreeMap<>(),files=new HashMap<>();
    private final Map<String,String> filesByPath=new HashMap<>(),importOrigins=new HashMap<>(),exportOrigins=new HashMap<>();
    private final Map<String,SortedSet<String>> importCandidates=new HashMap<>();
    private final Map<String,JsonNode> importQuestions=new HashMap<>();
    private final Map<String,List<JsonNode>> bindingWrites=new HashMap<>();
    private final NavigableMap<String,Origins> exportGraph=new TreeMap<>();
    private final Map<String,Set<String>> explicitExports=new HashMap<>();
    private final Map<String,Origins> importStates=new HashMap<>();
    private final Map<String,String> cjsObjects=new HashMap<>(),moduleContexts=new HashMap<>();
    private ModuleSurfaces surfaces;
    private ResolverContexts contextIndex;
    public NativeResolver(ObjectNode bundle,ObjectNode catalog,List<ObjectNode> payloads,Keys keys){this(bundle,catalog,payloads,keys,null);}
    public NativeResolver(ObjectNode bundle,ObjectNode catalog,List<ObjectNode> payloads,Keys keys,ProjectInventory inventory){this.bundle=bundle;this.catalog=catalog;this.payloads=payloads;this.keys=keys;this.inventory=inventory;}
    static long resolveCalls;
    public void resolve() {
        resolveCalls++;
        contextIndex=new ResolverContexts(catalog,payloads);
        try(var progress=WorkProgress.begin("resolver_index_setup",-1)){
        for(JsonNode e:bundle.path("entities")){entities.put(e.path("id").asText(),e);progress.add(1);}
        for(JsonNode f:bundle.path("source_files")){files.put(f.path("id").asText(),f);filesByPath.put(f.path("path").asText(),f.path("id").asText());progress.add(1);}
        for(JsonNode p:payloads){for(JsonNode b:p.path("bindings")){bindings.put(b.path("entity_id").asText(),b);progress.add(1);}for(JsonNode m:p.path("module_occurrences")){modules.put(m.path("id").asText(),m);progress.add(1);}}
        progress.complete();}
        try(var resolutionProgress=WorkProgress.begin("resolver_resolution",-1)){
        List<ObjectNode> surfaceInputs=new ArrayList<>(payloads);surfaceInputs.add(catalog);surfaces=new ModuleSurfaces(surfaceInputs);
        for(var entry:WorkProgress.completedRows(new ArrayList<>(surfaces.unsafeBindings.entrySet()))){JsonNode binding=bindings.get(entry.getKey());if(binding!=null&&binding.has("initial_value_entity_id"))surfaces.unsafeBindings.computeIfAbsent(binding.path("initial_value_entity_id").asText(),k->new ArrayList<>()).addAll(entry.getValue());}
        for(JsonNode p:WorkProgress.completedRows(payloads))for(JsonNode ref:WorkProgress.completedRows(p.path("references")))if(ref.path("reference_kind").asText().equals("IDENTIFIER")&&Set.of("WRITE","READ_WRITE").contains(ref.path("access").asText())&&ref.path("resolution").path("status").asText().equals("RESOLVED_LOCAL"))bindingWrites.computeIfAbsent(ref.path("resolution").path("target").path("stable_id").asText(),k->new ArrayList<>()).add(ref);
        Set<String> lookupEvidenceIds=new HashSet<>();for(JsonNode e:WorkProgress.completedRows(catalog.path("evidence")))lookupEvidenceIds.add(e.path("id").asText());
        for(JsonNode m:WorkProgress.completedRows(modules.values())) {
            ObjectNode object=(ObjectNode)m;
            if(m.path("module_resolution").has("work_state")) {
                String spec=m.path("specifier_value").path("text").asText();String filePath=files.get(m.path("file_id").asText()).path("path").asText();
                String parent=filePath.contains("/")?filePath.substring(0,filePath.lastIndexOf('/')):"";
                String target=spec.startsWith(".")?filesByPath.get(Path.of(parent).resolve(spec).normalize().toString().replace('\\','/')):null;
                ObjectNode question=(ObjectNode)m.path("module_resolution");ObjectNode resolution;
                if(m.path("kind").asText().equals("REQUIRE_CALL")&&!isCommonjs(m.path("context_id").asText()))question.put("reason_code","COMMONJS_ENVIRONMENT_UNESTABLISHED");
                if(!m.path("specifier_value").path("representation").asText().equals("SCALAR_TEXT"))resolution=unresolved(m,question,"DYNAMIC_SPECIFIER_NOT_ENUMERATED");
                else if(inventory!=null) {
                    JsonNode profile=profile(m.path("context_id").asText());String mechanism=m.path("kind").asText().equals("REQUIRE_CALL")?"require":"import";
                    ObjectNode effective=profile.deepCopy();effective.set("conditions",Json.arr(mechanism,"default"));
                    var result=new ProjectLookup(inventory).lookup(filePath,spec,effective);
                    target=result.path()==null?null:filesByPath.get(result.path());
                    String ev=inventory.evidence(keys,(ArrayNode)catalog.path("evidence"),lookupEvidenceIds,"RESOLUTION_LOOKUP",m.path("id").asText(),"BOUNDED_LOOKUP_R11","Request="+mechanism+"; profile="+profile.path("id").asText()+"; effective_conditions="+Json.canonical(effective.path("conditions"))+"; effective_policy_sha256="+Keys.hash(effective)+"; Rule="+result.cause()+"; boundary="+inventory.policy.path("content_manifest_sha256").asText()+"; trace="+Json.canonical(result.trace()));
                    ((ArrayNode)question.path("evidence_refs")).add(ev);
                    resolution=dynamic(question)?qualifiedCandidate(m,question,target,spec):target!=null?inventory.admitted(result.path())?resolved(question,target,spec):excluded(m,question,target,result.path()):result.external()!=null?external(m,question,result.external(),"DECLARED_DEPENDENCY_NO_INSTALLED_CUSTODY","MODULE"):unresolved(m,question,result.cause());
                } else resolution=dynamic(question)?qualifiedCandidate(m,question,target,spec):target!=null?resolved(question,target,spec):unresolved(m,question,"MODULE_OUTSIDE_EXACT_SELECTED_INVENTORY");
                object.set("module_resolution",resolution);object.put("enumeration_completeness",resolution.path("candidate_completeness").asText());
            }
            if(m.path("loader_resolution").has("work_state"))object.set("loader_resolution",dynamic(m.path("loader_resolution"))?unresolved(m,m.path("loader_resolution"),"DYNAMIC_ENVIRONMENT_TARGET_UNKNOWN"):isCommonjs(m.path("context_id").asText())?external(m,m.path("loader_resolution"),"require","COMMONJS_LANGUAGE_ENVIRONMENT","BINDING"):unresolved(m,m.path("loader_resolution"),"COMMONJS_ENVIRONMENT_UNESTABLISHED"));
        }
        for(JsonNode m:WorkProgress.completedRows(modules.values()))moduleContexts.put(m.path("id").asText(),targetGraphFile(m));
        linkExports();
        for(JsonNode p:WorkProgress.completedRows(payloads)) {
            for(JsonNode ref:WorkProgress.completedRows(p.path("references")))if(ref.path("resolution").has("work_state")) {
                String name=ref.path("requested_name").asText();
                boolean commonjs=isCommonjs(ref.path("context_id").asText());
                boolean dynamic=ref.path("availability").asText().equals("DYNAMIC_ENVIRONMENT");
                ObjectNode member=(ref.path("reference_kind").asText().equals("MEMBER")||ref.path("reference_kind").asText().equals("JSX_COMPONENT")&&ref.has("receiver_span"))?memberQuestion(ref):null;
                ((ObjectNode)ref).set("resolution",member!=null?member:!dynamic&&commonjs&&ref.path("reference_kind").asText().equals("IDENTIFIER")&&Set.of("module","exports","require").contains(name)?external(ref,ref.path("resolution"),name,"COMMONJS_LANGUAGE_ENVIRONMENT","BINDING"):unresolved(ref,ref.path("resolution"),dynamic?"DYNAMIC_ENVIRONMENT_TARGET_UNKNOWN":"LEXICAL_OR_RECEIVER_TARGET_UNKNOWN"));
            }
            for(JsonNode property:WorkProgress.completedRows(p.path("property_occurrences")))if(property.path("receiver_resolution").has("work_state"))((ObjectNode)property).set("receiver_resolution",unresolved(property,property.path("receiver_resolution"),"WRITTEN_RECEIVER_DOES_NOT_ESTABLISH_RUNTIME_OBJECT"));
            for(JsonNode s:WorkProgress.completedRows(p.path("structural_relations")))if(s.path("resolution").has("work_state")) {
                ((ObjectNode)s).set("resolution",callableQuestion(s,s.path("resolution")));
            }
        }
        List<JsonNode> directInputs=new ArrayList<>(payloads);directInputs.add(catalog);
        DirectCallee direct=new DirectCallee(bundle.path("entities"),bundle.path("executables"),bundle.path("source_files"),directInputs);
        for(JsonNode site:WorkProgress.completedRows(bundle.path("invocation_sites")))if(site.path("declared_target").has("work_state")) {
            DirectCallee.Decision decision=direct.evaluate(site);
            if(decision.proved()) {
                ObjectNode evidence=DirectCallee.evidence(site,decision,keys);((ArrayNode)catalog.path("evidence")).add(evidence);
                ((ObjectNode)site).set("declared_target",DirectCallee.question(site.path("declared_target"),decision,evidence.path("id").asText()));
            } else ((ObjectNode)site).set("declared_target",callableQuestion(site,site.path("declared_target")));
        }
        refreshMirrors();
        resolutionProgress.complete();}
    }
    private JsonNode profile(String context){return contextIndex.profile(context);}
    private ObjectNode excluded(JsonNode occurrence,JsonNode q,String file,String path) {
        JsonNode f=files.get(file);String context=occurrence.path("context_id").asText();ObjectNode e=keys.record("excluded-symbol","file",file,"context",context,"symbol_kind","MODULE","source_anchor",path,"descriptor",path);
        e.setAll(Json.obj("context_id",context,"file_id",file,"scope_root_id",f.path("source_root_id"),"descriptor",path,"symbol_kind","MODULE","evidence_refs",q.path("evidence_refs"),"requirement_refs",DevelopmentAnalysis.REQ));
        if(!catalog.path("excluded_symbols").findValuesAsText("id").contains(e.path("id").asText()))((ArrayNode)catalog.path("excluded_symbols")).add(e);
        return Json.obj("requested",true,"attempted",true,"status","RESOLVED_PROJECT_EXCLUDED","target",Json.obj("reference_kind","PROJECT_EXCLUDED","stable_id",e.path("id"),"descriptor",path,"scope_root_id",f.path("source_root_id")),"candidates",Json.arr(),"diagnostic_ids",Json.arr(),"evidence_refs",q.path("evidence_refs"),"candidate_completeness","COMPLETE");
    }
    private String moduleFile(JsonNode m){return m.path("module_resolution").path("status").asText().equals("RESOLVED_LOCAL")?m.path("module_resolution").path("target").path("stable_id").asText():null;}
    private String graphFile(JsonNode m){return m.path("file_id").asText()+"|"+m.path("context_id").asText();}
    private String targetGraphFile(JsonNode m){return contextIndex.target(moduleFile(m),m.path("context_id").asText());}
    private Origins state(String key) {
        int split=key.lastIndexOf('|');String file=key.substring(0,split),name=key.substring(split+1);
        Origins result=exportGraph.getOrDefault(key,new Origins()).copy();
        result.add(exportGraph.getOrDefault(file+"|<cjs>",new Origins()));
        if(!exportGraph.containsKey(key))result.add(exportGraph.getOrDefault(file+"|<object-unknown>",new Origins()));
        if(!explicitExports.getOrDefault(file,Set.of()).contains(name))result.add(exportGraph.getOrDefault(file+"|*",new Origins()));
        String physical=file.substring(0,file.indexOf('|'));
        // An observed export still supplies useful candidates, but unobserved writes
        // in a restricted provider prevent a complete value-origin claim.
        if(files.getOrDefault(physical,Json.obj()).has("source_view"))result.uncertain(physical);
        return result;
    }
    private Origins slot(String key){return exportGraph.computeIfAbsent(key,k->new Origins());}
    private static String cjsMemberName(String name){return name.equals("default")?"<default-property>":name;}
    private Origins requestState(JsonNode m,JsonNode b) {
        String target=moduleContexts.get(m.path("id").asText());Origins result=new Origins().input(m.path("id").asText());
        if(target==null)return result.uncertain(m.path("id").asText());
        if(b.path("kind").asText().equals("NAMESPACE")){result.namespaces.add(target);return result;}
        String name=b.path("imported_name").asText();if(m.path("kind").asText().equals("REQUIRE_CALL")&&!b.path("kind").asText().equals("DEFAULT"))name=cjsMemberName(name);
        result.add(state(target+"|"+name));return result;
    }
    private void linkExports() {
        try(var progress=WorkProgress.begin("resolver_export_graph",-1)){
        Map<String,Map.Entry<JsonNode,JsonNode>> importRequests=new HashMap<>();List<Map.Entry<String,String>> forwards=new ArrayList<>();
        for(JsonNode m:WorkProgress.completedRows(modules.values()))if(Set.of("IMPORT_STATIC","REQUIRE_CALL").contains(m.path("kind").asText()))for(JsonNode b:WorkProgress.completedRows(m.path("bindings")))if(b.has("local_binding_id"))importRequests.put(b.path("local_binding_id").asText(),Map.entry(m,b));
        for(JsonNode m:WorkProgress.completedRows(modules.values()))for(JsonNode b:WorkProgress.completedRows(m.path("bindings")))if(b.has("exported_name")) {
            String file=graphFile(m),name=b.path("exported_name").asText(),key=file+"|"+name;
            explicitExports.computeIfAbsent(file,k->new HashSet<>()).add(name);
            if(!m.path("kind").asText().equals("EXPORT_LOCAL"))continue;
            Origins seed=slot(key).input(m.path("id").asText());
            if(b.has("local_binding_id")) {
                String local=b.path("local_binding_id").asText();var request=importRequests.get(local);
                if(request!=null){JsonNode source=request.getKey(),clause=request.getValue();String target=moduleContexts.get(source.path("id").asText());if(target==null)seed.uncertain(source.path("id").asText());else if(clause.path("kind").asText().equals("NAMESPACE"))seed.add(requestState(source,clause));else forwards.add(Map.entry(key,target+"|"+clause.path("imported_name").asText()));}
                else seed.values.add(local);
            }
            for(JsonNode hint:WorkProgress.completedRows(b.path("target").path("local_hints")))seed.values.add(hint.path("stable_id").asText());
            if(b.path("target").path("reason_code").asText().equals("DEFAULT_EXPRESSION_VALUE_PARTIAL"))seed.uncertain(m.path("id").asText());
        }
        List<JsonNode> ordered=new ArrayList<>(modules.values());ordered.sort(Comparator.comparing(this::graphFile).thenComparingInt(m->m.path("span").path("start_original_byte").asInt()));
        for(JsonNode m:WorkProgress.completedRows(ordered))if(m.path("kind").asText().equals("COMMONJS_EXPORT_WRITE"))for(JsonNode b:WorkProgress.completedRows(m.path("bindings"))) {
            String file=graphFile(m),mid=m.path("id").asText(),key=file+"|"+b.path("exported_name").asText(),reason=b.path("target").path("reason_code").asText();
            if(!reason.equals("CJS_REPLACE_SOURCE_ORIGIN")&&!reason.equals("CJS_MUTATION_UNCERTAIN"))key=file+"|"+cjsMemberName(b.path("exported_name").asText());
            if(reason.equals("CJS_DETACHED_EXPORTS"))continue;
            if(!isCommonjs(m.path("context_id").asText())||reason.equals("CJS_MUTATION_UNCERTAIN")) {
                slot(file+"|<cjs>").uncertain(mid);
                for(JsonNode hint:WorkProgress.completedRows(b.path("target").path("local_hints"))) {
                    String origin=hint.path("stable_id").asText();slot(key).values.add(origin);slot(key).uncertain(mid);
                    if(entities.getOrDefault(origin,Json.obj()).path("kind").asText().equals("OBJECT"))for(var member:WorkProgress.completedRows(surfaces.object(origin).named.entrySet()))slot(file+"|"+cjsMemberName(member.getKey())).add(member.getValue().copy().uncertain(mid));
                }
                continue;
            }
            if(reason.equals("CJS_DELETE_NAMED")){exportGraph.put(key,new Origins().uncertain(mid));continue;}
            if(reason.equals("CJS_NAMED_MUTATION_UNCERTAIN")){slot(key).uncertain(mid);for(JsonNode hint:WorkProgress.completedRows(b.path("target").path("local_hints")))slot(key).values.add(hint.path("stable_id").asText());continue;}
            if(reason.equals("CJS_REPLACE_SOURCE_ORIGIN"))exportGraph.subMap(file+"|",true,file+"|\uffff",true).clear();
            Origins source=new Origins().input(mid);for(JsonNode hint:WorkProgress.completedRows(b.path("target").path("local_hints")))source.values.add(hint.path("stable_id").asText());exportGraph.put(key,source);
            if(reason.equals("CJS_REPLACE_SOURCE_ORIGIN")&&source.values.size()==1) {
                String origin=source.values.first(),object=surfaces.exportedObjects.getOrDefault(origin,origin);if(entities.getOrDefault(object,Json.obj()).path("kind").asText().equals("OBJECT")) {
                    ModuleSurfaces.ObjectMembers members=surfaces.object(object);
                    for(var member:WorkProgress.completedRows(members.named.entrySet())) {
                        Origins value=member.getValue().copy().input(mid);if(surfaces.exportedObjects.containsKey(origin))value.input(origin).input(surfaces.exportedObjectEvidence.get(origin));
                        exportGraph.put(file+"|"+cjsMemberName(member.getKey()),value);
                    }
                    exportGraph.put(file+"|<object-unknown>",members.unknown.copy().input(mid));
                }
            }
        }
        for(JsonNode m:WorkProgress.completedRows(modules.values()))if(moduleContexts.get(m.path("id").asText())==null) {
            if(m.path("kind").asText().equals("EXPORT_STAR"))slot(graphFile(m)+"|*").uncertain(m.path("id").asText());
            if(m.path("kind").asText().equals("EXPORT_FROM"))for(JsonNode b:WorkProgress.completedRows(m.path("bindings")))slot(graphFile(m)+"|"+b.path("exported_name").asText()).uncertain(m.path("id").asText());
        }
        // Monotone finite source sets. Namespace provenance stays internal to this graph.
        boolean changed=true;long rounds=0,limit=Math.max(1L,(long)modules.size()*(bindings.size()+(long)entities.size()+1));
        while(changed) {
            if(++rounds>limit)throw new IllegalArgumentException("EXPORT_GRAPH_WORK_CAP");changed=false;
            for(var edge:WorkProgress.completedRows(forwards))changed|=slot(edge.getKey()).add(state(edge.getValue()));
            for(JsonNode m:WorkProgress.completedRows(modules.values())) {
                String target=moduleContexts.get(m.path("id").asText()),file=graphFile(m),kind=m.path("kind").asText();if(target==null)continue;
                if(kind.equals("EXPORT_FROM"))for(JsonNode b:WorkProgress.completedRows(m.path("bindings")))changed|=slot(file+"|"+b.path("exported_name").asText()).add(requestState(m,b));
                if(kind.equals("EXPORT_STAR")) {
                    changed|=slot(file+"|*").add(state(target+"|*"));
                    for(var entry:WorkProgress.completedRows(new ArrayList<>(exportGraph.subMap(target+"|",true,target+"|\uffff",true).entrySet()))) {
                        String name=entry.getKey().substring(target.length()+1);
                        if(!name.equals("default")&&!name.equals("*")&&!name.startsWith("<")&&!explicitExports.getOrDefault(file,Set.of()).contains(name))changed|=slot(file+"|"+name).add(state(entry.getKey()).input(m.path("id").asText()));
                    }
                }
            }
        }
        for(JsonNode m:WorkProgress.completedRows(modules.values()))for(JsonNode b:WorkProgress.completedRows(m.path("bindings"))) {
            String kind=m.path("kind").asText(),reason=b.path("target").path("reason_code").asText();Origins source;
            if(Set.of("IMPORT_STATIC","REQUIRE_CALL","EXPORT_FROM").contains(kind))source=requestState(m,b);
            else if(kind.equals("EXPORT_LOCAL"))source=state(graphFile(m)+"|"+b.path("exported_name").asText());
            else if(kind.equals("COMMONJS_EXPORT_WRITE")) {
                source=new Origins().input(m.path("id").asText());
                if(!reason.equals("CJS_DELETE_NAMED")&&!reason.equals("CJS_DETACHED_EXPORTS"))for(JsonNode hint:WorkProgress.completedRows(b.path("target").path("local_hints")))source.values.add(hint.path("stable_id").asText());
                if(!isCommonjs(m.path("context_id").asText())||Set.of("CJS_MUTATION_UNCERTAIN","CJS_NAMED_MUTATION_UNCERTAIN","CJS_DETACHED_EXPORTS","CJS_DELETE_NAMED").contains(reason))source.uncertain(m.path("id").asText());
            } else continue;
            if(kind.equals("REQUIRE_CALL")&&!m.path("loader_resolution").path("status").asText().equals("RESOLVED_EXTERNAL"))source.uncertain(m.path("id").asText());
            ObjectNode q=originQuestion(m,b.path("ordinal").asText(),source,"MODULE_SOURCE_ORIGIN_R11","Source operation="+reason+"; binding origins and captured value associations are distinct; CommonJS properties and default expressions are not live reexports");
            ((ObjectNode)b).set("target",q);
            if(Set.of("IMPORT_STATIC","REQUIRE_CALL").contains(kind)&&b.has("local_binding_id")) {
                String binding=b.path("local_binding_id").asText();importStates.put(binding,source);importCandidates.put(binding,source.values);importQuestions.put(binding,q);
                if(q.path("status").asText().equals("RESOLVED_LOCAL"))importOrigins.put(binding,source.values.first());
                if(kind.equals("REQUIRE_CALL")&&b.path("imported_name").asText().equals("default")&&moduleContexts.get(m.path("id").asText())!=null)cjsObjects.put(binding,moduleContexts.get(m.path("id").asText()));
            }
        }
        progress.complete();}
    }
    private ObjectNode originQuestion(JsonNode occurrence,String ordinal,Origins source,String rule,String description) {
        if(source.uncertainty.stream().anyMatch(id->files.getOrDefault(id,Json.obj()).has("source_view")))description+="; restricted provider may contain unobserved export/value writes";
        SortedSet<String> inputs=new TreeSet<>(source.inputs);inputs.addAll(source.values);inputs.addAll(source.uncertainty);inputs.add(occurrence.path("id").asText());
        ObjectNode ev=keys.record("evidence","evidence_kind","DECLARATION_LINK","input_anchor",occurrence.path("id").asText()+":"+ordinal,"rule_or_none",rule,"occurrence_ordinal","0");
        ev.setAll(Json.obj("kind","DECLARATION_LINK","description",description+"; namespace provenance count="+source.namespaces.size()+"; source association only, evaluation NOT_EXECUTED and dispatch UNKNOWN","input_ids",Json.node(inputs),"diagnostic_ids",Json.arr(),"requirement_refs",DevelopmentAnalysis.REQ,"rule_id",rule));((ArrayNode)catalog.path("evidence")).add(ev);
        JsonNode q=Json.obj("evidence_refs",Json.arr(ev.path("id")));boolean partial=!source.uncertainty.isEmpty()||!source.namespaces.isEmpty();
        if(source.values.size()==1&&!partial)return resolved(q,source.values.first(),"qualified source origin; no runtime value claim");
        ObjectNode result=unresolved(occurrence,q,!source.namespaces.isEmpty()?"NAMESPACE_VALUE_NOT_MATERIALIZED":partial?"EXPORT_SURFACE_INCOMPLETE":source.values.isEmpty()?"EXPORT_ORIGIN_UNESTABLISHED":"AMBIGUOUS_EXPORT_ORIGIN");
        if(!source.values.isEmpty()){result.put("status",source.values.size()>1?"AMBIGUOUS":"RECOVERED_PARTIAL");result.put("candidate_completeness",partial?"PARTIAL":"COMPLETE");for(String origin:WorkProgress.completedRows(source.values))((ArrayNode)result.path("candidates")).add(Json.obj("reference_kind","LOCAL","stable_id",origin,"descriptor","distinct source origin"));}
        return result;
    }
    private ObjectNode memberQuestion(JsonNode reference) {
        String name=ModuleSurfaces.key(reference);JsonNode receiver=surfaces.referenceAt(reference,reference.path("receiver_span"));
        if(name==null||receiver==null||!receiver.path("reference_kind").asText().equals("IDENTIFIER")||!receiver.path("resolution").path("status").asText().equals("RESOLVED_LOCAL"))return null;
        String binding=receiver.path("resolution").path("target").path("stable_id").asText();Origins imported=importStates.get(binding),result=new Origins().input(receiver.path("id").asText());boolean applicable=false;
        if(imported!=null) {
            result.inputs.addAll(imported.inputs);result.uncertainty.addAll(imported.uncertainty);
            for(String namespace:WorkProgress.completedRows(imported.namespaces)){result.add(state(namespace+"|"+name));applicable=true;}
            if(imported.namespaces.size()>1)result.uncertain(receiver.path("id").asText());
        }
        if(cjsObjects.containsKey(binding)){result.add(state(cjsObjects.get(binding)+"|"+cjsMemberName(name)));applicable=true;}
        else {
            Set<String> origins=imported==null?Set.of(binding):imported.values;
            for(String id:WorkProgress.completedRows(origins)) {
                JsonNode value=bindings.get(id);String object=value==null?id:value.path("initial_value_entity_id").asText();
                if(entities.getOrDefault(object,Json.obj()).path("kind").asText().equals("OBJECT")) {
                    applicable=true;result.add(surfaces.object(object).get(name));result.inputs.add(id);
                    for(String ev:WorkProgress.completedRows(surfaces.unsafeBindings.getOrDefault(id,List.of())))result.uncertain(ev);
                }
            }
            if(imported!=null&&origins.size()>1)result.uncertain(receiver.path("id").asText());
        }
        if(!applicable)return null;
        for(String ev:WorkProgress.completedRows(surfaces.unsafeBindings.getOrDefault(binding,List.of())))result.uncertain(ev);
        return originQuestion(reference,"0",result,"STATIC_MODULE_MEMBER_R11","Receiver reference retained separately; static key="+name+"; selected member follows module/export/object provenance, not receiver spelling");
    }
    private ObjectNode callableQuestion(JsonNode occurrence,JsonNode question) {
        ObjectNode q=question.deepCopy();SortedSet<String> targets=new TreeSet<>();boolean partial=false;
        JsonNode member=occurrence.has("callee_binding_reference_id")?surfaces.references.get(occurrence.path("callee_binding_reference_id").asText()):surfaces.referenceAt(occurrence,occurrence.path("span"));
        if(member!=null&&member.path("reference_kind").asText().equals("MEMBER")) {
            JsonNode source=member.path("resolution");ArrayNode hints=Json.arr();if(source.has("target"))hints.add(source.path("target"));else for(JsonNode candidate:WorkProgress.completedRows(source.path("candidates")))hints.add(candidate);
            q.set("local_hints",hints);partial=!source.path("status").asText().equals("RESOLVED_LOCAL");
            for(JsonNode ev:WorkProgress.completedRows(source.path("evidence_refs")))((ArrayNode)q.path("evidence_refs")).add(ev);
        }
        for(JsonNode hint:WorkProgress.completedRows(q.path("local_hints"))) {
            String binding=hint.path("stable_id").asText();JsonNode imported=importQuestions.get(binding);
            if(imported!=null){partial|=!imported.path("candidate_completeness").asText().equals("COMPLETE");for(JsonNode ev:WorkProgress.completedRows(imported.path("evidence_refs")))if(!NativeFinalization.strings(q.path("evidence_refs")).contains(ev.asText()))((ArrayNode)q.path("evidence_refs")).add(ev);for(String origin:WorkProgress.completedRows(importCandidates.get(binding))){partial|=writtenCallable(origin,q);String target=callableOrigin(origin);if(target!=null)targets.add(target);else partial=true;}}
            else {partial|=writtenCallable(binding,q);String target=callableOrigin(binding);if(target!=null)targets.add(target);}
        }
        if(question.path("question_kind").asText().equals("STRUCTURAL_TARGET"))targets.removeIf(id->!entities.get(id).path("kind").asText().equals("CLASS"));
        if(targets.size()==1&&!partial&&!dynamic(q))return resolved(q,targets.first(),entities.get(targets.first()).path("name").asText("anonymous source declaration"));
        ObjectNode result=unresolved(occurrence,q,dynamic(q)?q.path("reason_code").asText():targets.isEmpty()?"CALLABLE_SOURCE_DECLARATION_UNESTABLISHED":"CALLABLE_ORIGIN_NOT_UNIQUE_OR_INCOMPLETE");
        if(!targets.isEmpty()){result.put("status",targets.size()>1?"AMBIGUOUS":"RECOVERED_PARTIAL");result.put("candidate_completeness",partial||dynamic(q)||targets.size()==1?"PARTIAL":"COMPLETE");for(String target:WorkProgress.completedRows(targets))((ArrayNode)result.path("candidates")).add(Json.obj("reference_kind","LOCAL","stable_id",target,"descriptor","callable source declaration candidate"));}
        return result;
    }
    private boolean writtenCallable(String id,ObjectNode question) {
        Set<String> seen=new HashSet<>();boolean written=false;
        while(seen.add(id)) {
            // Variable initializer values may become stale. Authored function/class declarations
            // retain their existing static declaration link; runtime dispatch remains UNKNOWN.
            boolean initializerValue=Set.of("VAR","LET","CONST").contains(bindings.getOrDefault(id,Json.obj()).path("binding_kind").asText());
            for(JsonNode ref:WorkProgress.completedRows(initializerValue?bindingWrites.getOrDefault(id,List.of()):List.<JsonNode>of())) {
                written=true;
                for(JsonNode ev:WorkProgress.completedRows(ref.path("resolution").path("evidence_refs")))if(!NativeFinalization.strings(question.path("evidence_refs")).contains(ev.asText()))((ArrayNode)question.path("evidence_refs")).add(ev);
            }
            if(!importOrigins.containsKey(id))break;id=importOrigins.get(id);
        }
        return written;
    }
    static final Set<String> MIRROR_KINDS=Set.of("LEXICAL_REFERENCE","MODULE_REFERENCE","DECLARES_BINDING","DECLARES_FIELD","INVOKES_DECLARED");
    public void refreshMirrors() {
        try(var progress=WorkProgress.begin("resolver_mirrors",-1)){
        // Rebuild only derived mirrors. The source occurrence and its candidate keep their identities.
        Json.removeIf((ArrayNode)bundle.path("relations"),r->{boolean remove=r.has("source_occurrence_id")&&MIRROR_KINDS.contains(r.path("kind").asText());WorkProgress.unit();return remove;});
        for(JsonNode p:WorkProgress.completedRows(payloads)) {
            for(JsonNode ref:WorkProgress.completedRows(p.path("references")))mirror(ref,"LEXICAL_REFERENCE",ref.path("owner_id").asText(),ref.path("resolution"),"LEXICAL_BINDING");
            for(JsonNode m:WorkProgress.completedRows(p.path("module_occurrences"))) {
                ((ObjectNode)m).put("enumeration_completeness",m.path("module_resolution").path("candidate_completeness").asText());
                mirror(m,"MODULE_REFERENCE",m.path("owner_id").asText(),m.path("module_resolution"),"MODULE_RESOLUTION");
            }
            for(JsonNode d:WorkProgress.completedRows(p.path("declarations")))if(Set.of("BINDING_DECLARATION","FIELD_DETAIL").contains(d.path("kind").asText())) {
                boolean field=d.path("kind").asText().equals("FIELD_DETAIL");
                JsonNode resolution=Json.obj("status","RESOLVED_LOCAL","target",Json.obj("reference_kind","LOCAL","stable_id",d.path("base_entity_id")),"evidence_refs",Json.arr());mirror(d,field?"DECLARES_FIELD":"DECLARES_BINDING",d.path("owner_id").asText(),resolution,"SOURCE_SYNTAX");
            }
        }
        for(JsonNode site:WorkProgress.completedRows(bundle.path("invocation_sites")))mirror(site,"INVOKES_DECLARED",site.path("caller_id").asText(),site.path("declared_target"),"DECLARATION_LINK");
        progress.complete();}
    }
    private boolean isCommonjs(String context){return contextIndex.isCommonjs(context);}
    private String callableOrigin(String id) {
        Set<String> seen=new HashSet<>();while(importOrigins.containsKey(id)){if(!seen.add(id))return null;id=importOrigins.get(id);}JsonNode e=entities.get(id);
        if(e!=null&&Set.of("EXECUTABLE","CLASS").contains(e.path("kind").asText()))return id;
        JsonNode binding=bindings.get(id);if(binding!=null&&binding.has("initial_value_entity_id")){String target=binding.path("initial_value_entity_id").asText();JsonNode t=entities.get(target);if(t!=null&&Set.of("EXECUTABLE","CLASS").contains(t.path("kind").asText()))return target;}return null;
    }
    private ObjectNode resolved(JsonNode q,String target,String descriptor){return Json.obj("requested",true,"attempted",true,"status","RESOLVED_LOCAL","target",Json.obj("reference_kind","LOCAL","stable_id",target,"descriptor",descriptor),"candidates",Json.arr(),"diagnostic_ids",Json.arr(),"evidence_refs",q.path("evidence_refs"),"candidate_completeness","COMPLETE");}
    private static boolean dynamic(JsonNode q){return Set.of("DYNAMIC_ENVIRONMENT_TARGET_UNKNOWN","COMMONJS_ENVIRONMENT_UNESTABLISHED","UNSUPPORTED_DYNAMIC_IMPORT_OPTIONS").contains(q.path("reason_code").asText());}
    private ObjectNode qualifiedCandidate(JsonNode occurrence,JsonNode q,String candidate,String descriptor) {
        ObjectNode result=unresolved(occurrence,q,q.path("reason_code").asText("DYNAMIC_ENVIRONMENT_TARGET_UNKNOWN"));
        if(candidate!=null){result.put("status","RECOVERED_PARTIAL");result.put("candidate_completeness","PARTIAL");result.set("candidates",Json.arr(Json.obj("reference_kind","LOCAL","stable_id",candidate,"descriptor",descriptor)));}
        return result;
    }
    private ObjectNode unresolved(JsonNode occurrence,JsonNode q,String reason) {
        String context=occurrence.path("context_id").asText(),region=occurrence.path("region_id").asText();
        ObjectNode parameters=Json.obj("reason",reason,"question_evidence",Json.canonical(q.path("evidence_refs")));
        // Loader and file questions share one occurrence but are distinct failures.
        if(dynamic(q))parameters.set("question",q.path("question_kind"));
        ObjectNode identity=keys.record("diagnostic","code","JS-STATIC-TARGET-UNKNOWN","category","RESOLUTION","stage","RESOLUTION","context_or_none",context,"region_or_none",region,"source_anchor",Json.canonical(occurrence.path("span")),"parameters",Json.canonical(parameters),"related_facts",Json.canonical(Json.arr(occurrence.path("id"))));
        String diagnostic=identity.path("id").asText();
        ((ArrayNode)bundle.path("diagnostics")).add(Json.obj("diagnostic_id",diagnostic,"code","JS-STATIC-TARGET-UNKNOWN","category","RESOLUTION","severity","WARNING","stage","RESOLUTION","location",occurrence.path("span"),"parameters",parameters,"related_fact_ids",Json.arr(occurrence.path("id")),"disposition","CONTINUED","requirement_refs",DevelopmentAnalysis.REQ,"evidence_refs",q.path("evidence_refs"),"context_id",context,"region_id",region));
        return Json.obj("requested",true,"attempted",true,"status","UNRESOLVED","cause_code",reason,"candidates",Json.arr(),"diagnostic_ids",Json.arr(diagnostic),"evidence_refs",q.path("evidence_refs"),"candidate_completeness","UNENUMERATED");
    }
    private ObjectNode external(JsonNode occurrence,JsonNode q,String name,String origin,String symbolKind) {
        String context=occurrence.path("context_id").asText();ObjectNode e=keys.record("external","context",context,"origin",origin,"symbol_kind",symbolKind,"descriptor",name);
        String id=e.path("id").asText();if(!catalog.path("external_symbols").findValuesAsText("id").contains(id)) {
            e.setAll(Json.obj("context_id",context,"origin",origin,"symbol_kind",symbolKind,"descriptor",name,"evidence_refs",q.path("evidence_refs"),"requirement_refs",DevelopmentAnalysis.REQ));((ArrayNode)catalog.path("external_symbols")).add(e);
        }
        return Json.obj("requested",true,"attempted",true,"status","RESOLVED_EXTERNAL","target",Json.obj("reference_kind","EXTERNAL","external_id",id,"descriptor",name,"origin",origin),"candidates",Json.arr(),"diagnostic_ids",Json.arr(),"evidence_refs",q.path("evidence_refs"),"candidate_completeness","COMPLETE");
    }
    private void mirror(JsonNode occurrence,String kind,String source,JsonNode resolution,String channel) {
        if(!resolution.path("status").asText().startsWith("RESOLVED_"))return;
        String region=occurrence.path("region_id").asText(),context=occurrence.path("context_id").asText(),oid=occurrence.path("id").asText();JsonNode span=occurrence.path("span");
        ObjectNode relation=keys.record("relation","file",occurrence.path("file_id").asText(),"context",context,"region",region,"family",kind,"source_owner",oid,"start_original_byte",span.path("start_original_byte").asText(),"end_original_byte",span.path("end_original_byte").asText(),"role_ordinal","0");
        relation.setAll(Json.obj("kind",kind,"source_id",source,"target_reference",resolution.path("target"),"evidence_channel",channel,"requirement_refs",DevelopmentAnalysis.REQ,"context_id",context,"region_id",region,"evidence_refs",resolution.path("evidence_refs"),"source_occurrence_id",oid));if(kind.equals("INVOKES_DECLARED")){relation.set("declared_target",resolution);relation.put("site_id",oid);}((ArrayNode)bundle.path("relations")).add(relation);
    }
}

