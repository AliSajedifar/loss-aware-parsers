package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.networknt.schema.*;
import java.util.*;
import org.jsparser.common.Hashing;
import org.jsparser.source.SourceDocument;

public final class NativeValidation {
    private NativeValidation() {}
    public static void validate(ObjectNode bundle,JsonNode schema) {
        validateCore(bundle,schema); ProcessAccounting.validate(bundle);
    }
    static long coreInvocations;
    static void validateCore(ObjectNode bundle,JsonNode schema) { validateCore(bundle,schema,ids->{}); }
    static void validateCore(ObjectNode bundle,JsonNode schema,java.util.function.Consumer<Map<String,JsonNode>> checked) {
        coreInvocations++;
        // Expected-value/checker temporaries are not graph facts and must not enter the spill.
        JsonNodeFactory previousFactory=Json.MAPPER.getNodeFactory();Json.MAPPER.setNodeFactory(JsonNodeFactory.instance);
        try {
        validateCatalogScope(bundle);
        java.util.List<com.networknt.schema.Error> errors;
        try(var progress=WorkProgress.begin("schema_validation",-1)){
            var compiled=SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schema);
            var context=compiled.createExecutionContext();
            context.setWalkConfig(com.networknt.schema.walk.WalkConfig.builder().itemWalkHandler(new com.networknt.schema.walk.WalkHandler(){
                public boolean preWalk(ExecutionContext c,String keyword,JsonNode n,JsonNode root,com.networknt.schema.path.NodePath path,Schema sc,com.networknt.schema.keyword.KeywordValidator v){return true;}
                public void postWalk(ExecutionContext c,String keyword,JsonNode n,JsonNode root,com.networknt.schema.path.NodePath path,Schema sc,com.networknt.schema.keyword.KeywordValidator v,java.util.List<com.networknt.schema.Error> e){progress.add(1);}
            }).build());
            errors=compiled.walk(context,bundle,true).getErrors();progress.complete();
        }
        if(!errors.isEmpty())throw new IllegalArgumentException("RC1_SCHEMA: "+errors.subList(0,Math.min(15,errors.size())));
        ResourceLimits.progress("schema_validated",bundle.path("source_files").size());
        try(ExactNodeIndex ids=new ExactNodeIndex();ExactNodeIndex entities=ExactNodeIndex.rows(bundle.path("entities"),"id")){
        Map<String,SourceDocument> sources=new HashMap<>();collectDefinitions(bundle,schema,ids);
        IndexTelemetry.record("validation_definitions_live",null,ids,null);
        try(var custody=WorkProgress.begin("validation_source_custody",bundle.path("source_files").size())){
        for(JsonNode f:WorkProgress.completedRows(bundle.path("source_files"))) {
            if(f.path("acquisition_status").asText().equals("VIEW_ACQUIRED")){
                if(!SourceView.active(bundle)||f.has("original_content_base64"))throw new IllegalArgumentException("VIEW_FORMAT_OR_RAW_LEAK");SourceView v=SourceView.restore(f.path("source_view"));
                if(!f.path("original_hash").equals(v.descriptor.path("original_sha256"))||!f.path("original_byte_length").equals(v.descriptor.path("original_byte_length")))throw new IllegalArgumentException("VIEW_ORIGINAL_PROVENANCE");
                SourceDocument d=v.document(f.path("id").asText());if(!d.text().equals(f.path("canonical_utf8_text").asText())||d.canonicalUtf8Bytes().length!=f.path("canonical_utf8_length").asInt())throw new IllegalArgumentException("VIEW_DECODE_CUSTODY");sources.put(d.fileId(),d);continue;
            }
            if(!f.path("acquisition_status").asText().equals("ACQUIRED"))continue;
            byte[] bytes=Base64.getDecoder().decode(f.path("original_content_base64").asText());
            if(!Hashing.sha256Hex(bytes).equals(f.path("original_hash").asText())||bytes.length!=f.path("original_byte_length").asInt())throw new IllegalArgumentException("SOURCE_CUSTODY");
            if(f.path("decode_status").asText().equals("DECODED")){SourceDocument d=SourceDocument.decode(f.path("id").asText(),bytes,"UTF-8");if(!d.text().equals(f.path("canonical_utf8_text").asText())||d.canonicalUtf8Bytes().length!=f.path("canonical_utf8_length").asInt())throw new IllegalArgumentException("DECODE_CUSTODY");sources.put(d.fileId(),d);}

        }
        custody.complete();}
        ResourceLimits.progress("source_custody_validated",sources.size());
        try(ExactNodeIndex maps=ContainerValidation.prepare(bundle,sources);ExactNodeIndex activeDiagnostics=new ExactNodeIndex()){
        localChecks(bundle,sources,entities,maps,activeDiagnostics);
        references(bundle,schema,schema.path("$defs"),ids);
        try(var late=WorkProgress.begin("validation_post_references",-1)){
        for(JsonNode e:WorkProgress.completedRows(entities.values())) {
            if(e.has("owner_id")) {
                JsonNode owner=entities.get(e.path("owner_id").asText());if(owner==null||!owner.path("file_id").equals(e.path("file_id"))||!owner.path("context_id").equals(e.path("context_id")))throw new IllegalArgumentException("OWNER_FILE_CONTEXT");
                Set<String> seen=new HashSet<>();JsonNode cursor=e;while(cursor.has("owner_id")){if(!seen.add(cursor.path("id").asText()))throw new IllegalArgumentException("OWNER_CYCLE");cursor=entities.get(cursor.path("owner_id").asText());if(cursor==null)throw new IllegalArgumentException("MISSING_OWNER");}
            } else if(!e.path("kind").asText().equals("PROGRAM"))throw new IllegalArgumentException("MISSING_ENTITY_OWNER");
        }
        for(JsonNode ex:WorkProgress.completedRows(bundle.path("executables"))) {
            JsonNode e=entities.get(ex.path("entity_id").asText());if(!e.path("owner_id").equals(ex.path("owner_id")))throw new IllegalArgumentException("EXECUTABLE_OWNER_MISMATCH");
            String kind=ex.path("executable_kind").asText();
            if(Set.of("METHOD","GETTER","SETTER").contains(kind)) {JsonNode owner=entities.get(ex.path("owner_id").asText());if(!Set.of("CLASS","OBJECT").contains(owner.path("kind").asText())||!ex.path("home_object_id").equals(ex.path("owner_id")))throw new IllegalArgumentException("METHOD_HOME_OBJECT");}
            for(JsonNode parameter:WorkProgress.completedRows(ex.path("parameter_ids")))if(!entities.get(parameter.asText()).path("owner_id").equals(ex.path("entity_id")))throw new IllegalArgumentException("PARAMETER_OWNER");
        }
        for(JsonNode site:WorkProgress.completedRows(bundle.path("invocation_sites"))) {
            JsonNode caller=entities.get(site.path("caller_id").asText());if(caller==null||!Set.of("PROGRAM","EXECUTABLE","INITIALIZER").contains(caller.path("kind").asText()))throw new IllegalArgumentException("CALLER_KIND");
            JsonNode target=site.path("declared_target").path("target");if(target.path("reference_kind").asText().equals("LOCAL")&&!Set.of("EXECUTABLE","CLASS").contains(entities.get(target.path("stable_id").asText()).path("kind").asText()))throw new IllegalArgumentException("PARAMETER_IS_NOT_CALLABLE_TARGET");
            if(!site.path("runtime_dispatch").path("status").asText().equals("UNKNOWN")||!site.path("runtime_dispatch").path("candidate_completeness").asText().equals("UNENUMERATED")||!site.path("runtime_dispatch").path("candidates").isEmpty())throw new IllegalArgumentException("UNPROVEN_RUNTIME_DISPATCH");
        }
        try(var executionIndexes=new ExecutionValidation.Indexes(bundle,ids)){
        for(JsonNode ext:WorkProgress.completedRows(bundle.path("extensions")))if(ext.path("payload").path("payload_kind").asText().equals("SOURCE_SEMANTICS")) {
            JsonNode p=ext.path("payload");try(ExactNodeIndex properties=ExactNodeIndex.rows(p.path("property_occurrences"),"id")){
            for(JsonNode sequence:WorkProgress.completedRows(p.path("ordered_sequences"))) {int ordinal=0;for(JsonNode member:WorkProgress.completedRows(sequence.path("member_ids"))){JsonNode property=properties.get(member.asText());if(property!=null&&(!property.path("sequence_id").equals(sequence.path("id"))||property.path("ordinal").asInt()!=ordinal))throw new IllegalArgumentException("SOURCE_SEQUENCE_ORDER");ordinal++;}}
            }
            boolean sameFile=true;for(JsonNode element:WorkProgress.completedRows(p.path("array_elements")))if(!element.path("file_id").equals(p.path("source_file_id")))sameFile=false;
            // Only span keys with the elision's file can match. Malformed cross-file rows
            // retain the original whole-entity check rather than weakening its rejection.
            try(ExactNodeIndex entitySpans=PatternArrayValidation.entitySpans(sameFile?executionIndexes.entitiesByFile.getOrDefault(p.path("source_file_id"),List.of()):entities.values())){PatternArrayValidation.validate(p,entities,entitySpans.keySet());}
            ExecutionValidation.validate(bundle,p,entities,executionIndexes);
            for(JsonNode reference:WorkProgress.completedRows(p.path("references")))if(reference.path("resolution").path("status").asText().equals("RESOLVED_LOCAL")) {
                JsonNode target=ids.get(reference.path("resolution").path("target").path("stable_id").asText());
                if(reference.path("reference_kind").asText().equals("MEMBER")||reference.path("reference_kind").asText().equals("JSX_COMPONENT")&&reference.has("receiver_span")) {
                    if(target==null||!(Set.of("BINDING","EXECUTABLE","CLASS","OBJECT").contains(target.path("kind").asText())||target.path("id").asText().startsWith("literal:")))throw new IllegalArgumentException("MEMBER_SOURCE_TARGET_KIND");
                } else if(target==null||!target.path("kind").asText().equals("BINDING"))throw new IllegalArgumentException("LEXICAL_TARGET_NOT_BINDING");
            }
            for(JsonNode capture:WorkProgress.completedRows(p.path("captures")))if(!entities.get(capture.path("binding_id").asText()).path("kind").asText().equals("BINDING")||capture.path("reference_ids").isEmpty())throw new IllegalArgumentException("CAPTURE_WITHOUT_BINDING_REFERENCE");
        }
        }
        ResourceLimits.progress("native_owners_validated",entities.size());
        externalQuestionDomains(bundle,ids);
        validateParseStatuses(bundle,ids);
        late.complete();}
        NativeFinalization.validate(bundle,ids,activeDiagnostics.keySet());
        IndexTelemetry.record("validation_definitions_consumed",null,ids,null);
        ResourceLimits.progress("native_closure_validated",ids.size());
        if(bundle.path("entities").isEmpty()||bundle.path("coverage").path("observed_candidates").asInt()==0)throw new IllegalArgumentException("VACUOUS_NATIVE_OUTPUT");
        checked.accept(ids);
        }}} finally {Json.MAPPER.setNodeFactory(previousFactory);}
    }
    /** Independently reconstruct RC1 2.2 scope before a core result can authorize accounting. */
    static void validateCatalogScope(JsonNode bundle) {
        TreeSet<String> expected=new TreeSet<>();
        for(JsonNode unit:bundle.path("build_units")) {
            JsonNode id=unit.path("id");
            if(!id.isTextual()||!id.asText().matches("unit:[0-9a-f]{64}")||!expected.add(id.asText()))throw new IllegalArgumentException("CATALOG_BUILD_UNIT_DOMAIN_OR_DUPLICATE");
        }
        JsonNode catalog=null;int count=0;
        for(JsonNode ext:bundle.path("extensions"))if(ext.path("payload").path("payload_kind").asText().equals("CONTEXT_CATALOG")){catalog=ext;count++;}
        if(count!=1)throw new IllegalArgumentException("CATALOG_MULTIPLICITY");
        JsonNode subjects=catalog.path("subjects");
        if(expected.isEmpty()||!subjects.isArray()||subjects.size()!=expected.size())throw new IllegalArgumentException("CATALOG_SUBJECTS_EXACT_BUILD_UNITS");
        Iterator<String> ids=expected.iterator();
        for(JsonNode subject:subjects)if(!subject.isTextual()||!subject.asText().equals(ids.next()))throw new IllegalArgumentException("CATALOG_SUBJECTS_EXACT_BUILD_UNITS");
        String id=new org.jsparser.identity.Keys().id("extension","analysis",bundle.path("analysis").path("analysis_id").asText(),"payload_kind","CONTEXT_CATALOG","subject_ids",Json.canonical(Json.node(expected)));
        if(!catalog.path("id").asText().equals(id))throw new IllegalArgumentException("CATALOG_WRAPPER_IDENTITY");
    }
    private static void externalQuestionDomains(JsonNode bundle,Map<String,JsonNode> ids) {
        for(JsonNode p:NativeFinalization.payloads(bundle)) {
            for(JsonNode m:WorkProgress.completedRows(p.path("module_occurrences"))) {
                externalKind(m.path("module_resolution"),"MODULE",ids);
                externalKind(m.path("loader_resolution"),"BINDING",ids);
            }
            for(JsonNode r:WorkProgress.completedRows(p.path("references")))externalKind(r.path("resolution"),"BINDING",ids);
            for(JsonNode d:WorkProgress.completedRows(p.path("dependency_edges")))externalKind(d.path("resolution"),"MODULE",ids);
        }
        dynamicModuleJoins(bundle,ids);
    }
    private static void dynamicModuleJoins(JsonNode bundle,Map<String,JsonNode> ids) {
        try(ExactNodeIndex modules=new ExactNodeIndex()){
        for(JsonNode p:NativeFinalization.payloads(bundle))for(JsonNode m:WorkProgress.completedRows(p.path("module_occurrences")))if(m.path("kind").asText().equals("IMPORT_DYNAMIC")) {
            String id=m.path("base_invocation_site_id").asText();JsonNode site=ids.get(id);
            if(site==null||!site.path("kind").asText().equals("DYNAMIC_IMPORT")||!site.path("span").equals(m.path("span"))||!site.path("context_id").equals(m.path("context_id"))||!site.path("callee_span").equals(m.path("specifier_span"))||!m.path("bindings").isEmpty()||modules.put(id,m)!=null)throw new IllegalArgumentException("DYNAMIC_MODULE_SITE_JOIN");
        }
        for(JsonNode site:WorkProgress.completedRows(bundle.path("invocation_sites")))if(site.path("kind").asText().equals("DYNAMIC_IMPORT")) {
            if(!modules.containsKey(site.path("id").asText()))throw new IllegalArgumentException("DYNAMIC_MODULE_OBLIGATION_MISSING");
            if(site.has("callee_binding_reference_id")||!site.path("declared_target").path("status").asText().equals("NOT_APPLICABLE"))throw new IllegalArgumentException("DYNAMIC_IMPORT_NOT_A_CALLABLE");
        }
    }
    }
    private static void externalKind(JsonNode question,String expected,Map<String,JsonNode> ids) {
        List<JsonNode> targets=new ArrayList<>();targets.add(question.path("target"));question.path("candidates").forEach(targets::add);
        for(JsonNode target:targets)if(target.path("reference_kind").asText().equals("EXTERNAL")) {
            JsonNode record=ids.get(target.path("external_id").asText());
            if(record==null||!record.path("symbol_kind").asText().equals(expected))throw new IllegalArgumentException("EXTERNAL_QUESTION_KIND:"+expected);
        }
    }
    public static String aggregateParseStatus(JsonNode units) {
        int full=0,partial=0,failed=0,skipped=0;
        for(JsonNode u:units)switch(u.path("parse_status").asText()){case "PARSED_FULL"->full++;case "PARSED_PARTIAL"->partial++;case "PARSED_FAILED"->failed++;default->skipped++;}
        if(full+partial+failed==0)return "NOT_ATTEMPTED";
        if(full+partial==0)return "PARSED_FAILED";
        return partial+failed+skipped==0?"PARSED_FULL":"PARSED_PARTIAL";
    }
    private static void validateParseStatuses(JsonNode b,Map<String,JsonNode> ids) {
        try(ExactNodeIndex diagnostics=ExactNodeIndex.rows(b.path("diagnostics"),"diagnostic_id")){
        for(JsonNode p:NativeFinalization.payloads(b))if(p.path("payload_kind").asText().equals("SOURCE_SEMANTICS")) {
            JsonNode file=ids.get(p.path("source_file_id").asText());
            if(!file.path("parse_status").asText().equals(aggregateParseStatus(p.path("parse_units"))))throw new IllegalArgumentException("FILE_PARSE_AGGREGATE");
            if(p.path("parse_units").isEmpty()&&NativeFinalization.strings(file.path("diagnostic_ids")).stream().noneMatch(id->diagnostics.get(id).path("code").asText().equals("JS-NATIVE-NOT-ATTEMPTED")))throw new IllegalArgumentException("UNDIAGNOSED_NOT_ATTEMPTED");
            for(JsonNode u:WorkProgress.completedRows(p.path("parse_units"))) {
                String status=u.path("parse_status").asText();boolean parsed=Set.of("PARSED_FULL","PARSED_PARTIAL").contains(status),error=false;
                for(JsonNode id:WorkProgress.completedRows(u.path("diagnostic_ids")))if(diagnostics.get(id.asText()).path("code").asText().equals("JS-PARSE-ERROR"))error=true;
                JsonNode program=ids.get(u.path("program_entity_id").asText());
                if(parsed!=(program!=null)||parsed&&(!program.path("kind").asText().equals("PROGRAM")||!program.path("file_id").equals(u.path("file_id"))||!program.path("context_id").equals(u.path("context_id")))||error!=Set.of("PARSED_PARTIAL","PARSED_FAILED").contains(status))throw new IllegalArgumentException("PARSE_STATUS_EVIDENCE");
            }
        }
    }
    }
    private static final Set<String> DECLARED_SETS=Set.of("requirement_refs","active_requirements","diagnostic_ids","observed_candidate_ids");
    private static void declaredSetsWalk(JsonNode n,boolean normalize) {
        declaredSetsAt(n,normalize);
        if(n.isContainerNode())for(JsonNode child:n)declaredSetsWalk(child,normalize);
        if(n.isContainerNode())WorkProgress.unit();
    }
    private static void declaredSetsAt(JsonNode n,boolean normalize) {
        if(n.isObject())for(String key:DECLARED_SETS)if(n.has(key)) {
            if(n.path(key).size()>128){try(ExactNodeIndex set=new ExactNodeIndex()){
                for(JsonNode v:n.path(key)){if(!v.isTextual())throw new IllegalArgumentException("SET_VALUE_DOMAIN:"+key);set.addKey(v.asText());}
                if(normalize)NativeFinalization.setSortedKeys((ObjectNode)n,key,set);else if(!set.matchesSortedKeys(n.path(key)))throw new IllegalArgumentException("NONCANONICAL_SET:"+key);
            }continue;}
            JsonNode values=n.path(key);TreeSet<String> set=new TreeSet<>();for(JsonNode v:values){if(!v.isTextual())throw new IllegalArgumentException("SET_VALUE_DOMAIN:"+key);set.add(v.asText());}
            boolean same=NativeFinalization.strings(values).equals(new ArrayList<>(set));
            if(normalize){if(!same)((ObjectNode)n).set(key,Json.node(set));}else if(!same)throw new IllegalArgumentException("NONCANONICAL_SET:"+key);
        }
    }
    private static void checkDomainsAt(JsonNode n,Map<String,JsonNode> entities) {

        if(n.isObject()) {
            for(String field:List.of("file_id","source_file_id","context_id","region_id","source_root_id","syntax_profile_id","resolver_profile_id"))if(n.has(field)) {
                String prefix=switch(field){case "file_id","source_file_id"->"file:";case "source_root_id"->"root:";default->field.replace("_id","").replace('_','-')+":";};
                if(!n.path(field).asText().startsWith(prefix))throw new IllegalArgumentException("TYPED_REFERENCE_DOMAIN:"+field);
            }
            if(n.has("file_id")&&n.has("span")&&!n.path("file_id").equals(n.path("span").path("file_id")))throw new IllegalArgumentException("FACT_SPAN_FILE");
            for(String field:List.of("enclosing_scope_id","scope_id","parent_scope_id"))if(n.has(field)) {JsonNode scope=entities.get(n.path(field).asText());if(scope==null||!Set.of("PROGRAM","SCOPE").contains(scope.path("kind").asText()))throw new IllegalArgumentException("SCOPE_REFERENCE_DOMAIN");}
            if(n.has("binding_id")){JsonNode binding=entities.get(n.path("binding_id").asText());if(binding==null||!binding.path("kind").asText().equals("BINDING"))throw new IllegalArgumentException("BINDING_REFERENCE_DOMAIN");}
            if(n.has("kind")&&n.has("owner_id")&&n.has("extension_refs")) {
                String kind=n.path("kind").asText(),owner=entities.get(n.path("owner_id").asText()).path("kind").asText();
                if(kind.equals("BINDING")&&!Set.of("PROGRAM","SCOPE").contains(owner)||kind.equals("PARAMETER")&&!owner.equals("EXECUTABLE")||kind.equals("FIELD")&&!owner.equals("CLASS"))throw new IllegalArgumentException("NATIVE_OWNER_KIND");
            }
        }
    }
    private static void spansAt(JsonNode n,Map<String,SourceDocument> sources) {

        if(n.isObject()&&n.has("start_original_byte")) {
            SourceDocument source=sources.get(n.path("file_id").asText());if(source==null)throw new IllegalArgumentException("SPAN_FILE");
            int start=source.coordinates().utf16OffsetFromUtf8(n.path("start_utf8_byte").asInt()),end=source.coordinates().utf16OffsetFromUtf8(n.path("end_utf8_byte").asInt());
            JsonNode expected=ProjectionDecoder.spanNode(source.coordinates().spanFromUtf16(source.fileId(),start,end));
            // Serialized JSON has one integer domain; Jackson may reload a small long as an IntNode.
            if(!expected.equals(n)&&!Arrays.equals(Json.bytes(expected),Json.bytes(n)))throw new IllegalArgumentException("SPAN_COORDINATES");
        }
        if(n.isObject()&&n.has("exact_source_slice")&&n.has("span")) {
            JsonNode s=n.path("span");SourceDocument d=sources.get(s.path("file_id").asText());int a=d.coordinates().utf16OffsetFromUtf8(s.path("start_utf8_byte").asInt()),b=d.coordinates().utf16OffsetFromUtf8(s.path("end_utf8_byte").asInt());if(!d.text().substring(a,b).equals(n.path("exact_source_slice").asText()))throw new IllegalArgumentException("EXACT_SOURCE_SLICE");
        }
    }
    private static void referencesWalk(JsonNode n,JsonNode s,JsonNode defs,Map<String,JsonNode> ids) {

        if(s.has("$ref")){String def=s.path("$ref").asText().replace("#/$defs/","");if(def.equals("id")){if(!ids.containsKey(n.asText()))throw new IllegalArgumentException("DANGLING_GRAPH_REF:"+n);return;}referencesWalk(n,defs.path(def),defs,ids);return;}
        if(s.path("pattern").asText().startsWith("^diagnostic:")&&!ids.containsKey(n.asText()))throw new IllegalArgumentException("DANGLING_DIAGNOSTIC");
        if(n.isArray()){for(JsonNode child:n)referencesWalk(child,s.path("items"),defs,ids);return;}
        if(n.isObject()) {
            JsonNode properties=s.path("properties");
            if(s.has("oneOf")) {ObjectNode merged=Json.obj();for(JsonNode a:s.path("oneOf")){JsonNode d=a.has("$ref")?defs.path(a.path("$ref").asText().replace("#/$defs/","")):a;if(d.path("properties").isObject())merged.setAll((ObjectNode)d.path("properties"));}properties=merged;}
            Iterator<String> names=n.fieldNames();while(names.hasNext()){String field=names.next();if(properties.has(field))referencesWalk(n.path(field),properties.path(field),defs,ids);}
        }
        if(n.isContainerNode())WorkProgress.unit();
    }
    private static void resolutionsAt(JsonNode n) {

        if(n.isObject()&&n.has("work_state"))throw new IllegalArgumentException("UNDISCHARGED_HOST_QUESTION");
        if(n.isObject()&&n.has("requested")&&n.has("attempted")&&n.has("candidate_completeness")) {
            String status=n.path("status").asText();
            if(status.startsWith("RESOLVED_")){if(!n.has("target")||!n.path("candidates").isEmpty()||!n.path("candidate_completeness").asText().equals("COMPLETE")||n.path("evidence_refs").isEmpty())throw new IllegalArgumentException("RESOLUTION_ALGEBRA");}
            if(status.equals("UNRESOLVED")&&(n.has("target")||!n.path("candidates").isEmpty()||n.path("diagnostic_ids").isEmpty()||n.path("evidence_refs").isEmpty()||!n.path("candidate_completeness").asText().equals("UNENUMERATED")))throw new IllegalArgumentException("UNRESOLVED_ALGEBRA");
            if(status.equals("RECOVERED_PARTIAL")&&(!n.path("requested").asBoolean()||!n.path("attempted").asBoolean()||n.has("target")||n.path("candidates").size()>1||n.path("cause_code").asText().isEmpty()||n.path("diagnostic_ids").isEmpty()||n.path("evidence_refs").isEmpty()||!n.path("candidate_completeness").asText().equals(n.path("candidates").isEmpty()?"UNENUMERATED":"PARTIAL")))throw new IllegalArgumentException("RECOVERED_PARTIAL_ALGEBRA");
        }
    }
    /** One occurrence-sensitive read-only traversal after exact indexes and original maps exist.
     * No visited-ID suppression: duplicate definitions are rejected in the preceding definition pass.
     * Schema/path-sensitive references and normalization deliberately remain separate.
     */
    static void localChecks(JsonNode root,Map<String,SourceDocument> sources,Map<String,JsonNode> entities,Map<String,JsonNode> maps,ExactNodeIndex active){
        long containers=0,objects=0,spans=0,mapped=0,resolutions=0,sets=0;
        try(var progress=WorkProgress.begin("validation_local_predicates",-1)){
            Deque<Iterator<JsonNode>> stack=new ArrayDeque<>();stack.push(Collections.singleton(root).iterator());
            while(!stack.isEmpty()){
                Iterator<JsonNode> cursor=stack.peek();if(!cursor.hasNext()){stack.pop();continue;}
                JsonNode n=cursor.next();if(!n.isContainerNode())continue;
                if(n.isObject()){
                    objects++;if(n.has("start_original_byte"))spans++;if(n.has("source_segments"))mapped++;
                    if(n.has("requested")&&n.has("attempted")&&n.has("candidate_completeness"))resolutions++;
                    for(String key:DECLARED_SETS)if(n.has(key))sets++;
                    spansAt(n,sources);ContainerValidation.mappedFactAt(n,maps);resolutionsAt(n);checkDomainsAt(n,entities);declaredSetsAt(n,false);
                    NativeFinalization.activeDiagnosticsAt(n,active::addKey);
                }
                containers++;progress.add(1);stack.push(n.elements());
            }
            progress.complete();
        }
        IndexTelemetry.predicates("validation_local_predicates_coverage",containers,objects,spans,mapped,resolutions,objects,sets,objects);
    }
    public static void canonicalOrder(ObjectNode bundle) {
        try(var progress=WorkProgress.begin("canonical_order",-1)){
        declaredSets(bundle,true);
        for(String name:List.of("repository_snapshots","build_units","source_roots","scope_decisions","source_files","entities","lexical_facts","comment_facts","invocation_sites","relations","extensions"))sort((ArrayNode)bundle.path(name),"id");
        sort((ArrayNode)bundle.path("diagnostics"),"diagnostic_id");for(String name:List.of("types","executables","fields"))sort((ArrayNode)bundle.path(name),"entity_id");
        for(JsonNode ext:bundle.path("extensions")){ObjectNode payload=(ObjectNode)ext.path("payload");for(String name:List.of("contexts","syntax_profiles","resolver_profiles","memberships","dependency_edges","external_symbols","excluded_symbols","evidence","inventory_candidates","declarations","patterns","references","captures","ordered_sequences","array_elements","property_occurrences","module_occurrences","structural_relations","literals","native_candidate_universe","source_maps","parse_units"))if(payload.has(name))sort((ArrayNode)payload.path(name),"id");for(String name:List.of("scopes","bindings"))if(payload.has(name))sort((ArrayNode)payload.path(name),"entity_id");}
        sort((ArrayNode)bundle.path("coverage").path("events"),"candidate_id");progress.complete();
        }
    }
    static void normalizeSets(JsonNode n){declaredSets(n,true);}
    static ObjectNode lastNormalizationMetrics;
    static void sort(ArrayNode a,String field){
        // An already ordered array needs neither a packed permutation nor replacement writes.
        String previous=null;boolean ordered=true;
        for(JsonNode value:a){String key=value.path(field).asText();WorkProgress.unit();if(previous!=null&&previous.compareTo(key)>0){ordered=false;break;}previous=key;}
        if(ordered)return;
        // Stable primitive permutation over packed keys and store-qualified handles.
        // Equal keys preserve their input order; source-order arrays are never passed here.
        try(ExactNodeIndex rows=new ExactNodeIndex()){
            int n=a.size();int[] order=new int[n],scratch=new int[n],row=new int[n];
            for(int i=0;i<n;i++){JsonNode value=a.get(i);String key=value.path(field).asText();int ordinal=rows.ordinal(key);if(ordinal<0){ordinal=rows.size();rows.put(key,value);}row[i]=ordinal;order[i]=i;WorkProgress.unit();}
            // Separate handles preserve duplicate-key occurrences, including invalid inputs.
            try(NodeHandles values=new NodeHandles()){
                for(JsonNode value:a)values.add(value);
                for(long width=1;width<n;width*=2)for(long start=0;start<n;start+=2*width){int lo=(int)start,mid=(int)Math.min(start+width,n),hi=(int)Math.min(start+2*width,n),x=lo,y=mid;
                    for(int k=lo;k<hi;k++)scratch[k]=y>=hi||x<mid&&rows.compareKeys(row[order[x]],row[order[y]])<=0?order[x++]:order[y++];
                    System.arraycopy(scratch,lo,order,lo,hi-lo);
                }
                for(int i=0;i<n;i++){JsonNode value=values.get(order[i]);if(!GraphSpill.sameValue(a.get(i),value))a.set(i,value);WorkProgress.unit();}
            }
        }
    }
    private static void collectDefinitions(JsonNode n,JsonNode schema,Map<String,JsonNode> ids) {
        try(var progress=WorkProgress.begin("validation_collectDefinitions",-1)){
            var counts=DefinitionTraversal.collect(n,schema,ids,"1".equals(System.getProperty("jsparser.resources.index_telemetry")));
            IndexTelemetry.definitions(counts.json());progress.complete();
        }
    }
    private static void declaredSets(JsonNode n,boolean normalize) {
        if(normalize){
            GraphSpill store=WorkProgress.store;long start=System.nanoTime(),reads=store==null?0:store.read,writes=store==null?0:store.written,loads=store==null?0:store.loads,mutations=store==null?0:store.mutationVersion;
            long heapBefore=Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory();
            long visits=GraphWalk.local(n,"validation_declaredSets",node->declaredSetsAt(node,true));
            ObjectNode m=JsonNodeFactory.instance.objectNode();m.put("phase","storage_local_normalization").put("elapsed_ns",System.nanoTime()-start).put("container_visits",visits).put("stored_containers",GraphWalk.lastStoredCount).put("ordinary_containers",GraphWalk.lastOrdinaryCount).put("private_chunks",GraphWalk.lastLocalChunks).put("page_batches",GraphWalk.lastLocalPages).put("visited_pending_bytes",GraphWalk.lastBitsetBytes).put("logical_bytes_read",store==null?0:store.read-reads).put("logical_bytes_written",store==null?0:store.written-writes).put("page_misses",store==null?0:store.loads-loads).put("mutations",store==null?0:store.mutationVersion-mutations).put("heap_used_before",heapBefore).put("heap_used_after",Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory()).put("heap_max",Runtime.getRuntime().maxMemory()).put("physical_disk_bytes","NOT_MEASURED").put("nested_in_finalization",true);
            lastNormalizationMetrics=m;return;
        }
        try(var progress=WorkProgress.begin("validation_declaredSets",-1)){declaredSetsWalk(n,false);progress.complete();}
    }
    private static void references(JsonNode n,JsonNode s,JsonNode defs,Map<String,JsonNode> ids) {try(var progress=WorkProgress.begin("validation_references",-1)){referencesWalk(n,s,defs,ids);progress.complete();}}
}
