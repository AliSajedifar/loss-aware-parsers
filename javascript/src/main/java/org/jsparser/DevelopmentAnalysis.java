package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.jsparser.common.Hashing;
import org.jsparser.identity.Keys;
import org.jsparser.source.SourceDocument;

/** Canonical native development output for a declared immutable source collection. */
public final class DevelopmentAnalysis {
    public static final String PROFILE="JAVASCRIPT_NATIVE_MONOLITH_V1_RC1",SCHEMA="javascript-bundle-0.1.0-rc1",EXT="javascript-static-semantics-0.1.0-rc1";
    public static final ArrayNode REQ=Json.arr("JSR-SRC-001","JSR-CTX-001","JSR-CON-001","JSR-OWN-001","JSR-BND-001","JSR-ORD-001","JSR-RES-001","JSR-MOD-001","JSR-COV-001","JSR-DIA-001","JSR-ID-001","JSR-SER-001","JSR-VAL-001","JSR-INT-001");
    private final Path project;
    private final WorkerSession worker;
    private final Keys keys=new Keys();
    private final ObjectNode bundle=Json.obj(),catalog=Json.obj();
    private JsonNode schema;
    private String schemaVersion=SCHEMA,profileName=PROFILE,extensionVersion=EXT;
    private final Map<String,String> dimensions=new LinkedHashMap<>();
    private final Map<String,FileState> files=new LinkedHashMap<>();
    private final Map<String,ObjectNode> syntax=new HashMap<>(),contexts=new HashMap<>();
    private final List<ProjectionDecoder> projections=new ArrayList<>();
    private final List<WorkerSession.Result> phases=new ArrayList<>();
    private final ArrayNode events=Json.arr(),metrics=Json.arr();
    private ProjectInventory projectInventory;
    private ProcessAccounting processAccounting;
    private boolean retainTrace=true;
    private GraphSpill graph;
    private Path recoveryPath;private JsonNode recoveryRequest;
    DevelopmentAnalysis recoverable(Path path,JsonNode request){recoveryPath=path;recoveryRequest=request;return this;}
    DevelopmentAnalysis withoutTransientTrace()throws java.io.IOException{retainTrace=false;graph=GraphSpill.configured(project);return this;}
    void closeGraph()throws java.io.IOException{if(graph!=null){graph.flushAndEvict();graph.snapshot();graph.close();}}
    public Output analyze(ProjectInventory inventory)throws Exception {this.projectInventory=inventory;if(inventory.viewMode()){worker.sourceViews();schema=SourceView.schema(project,true);schemaVersion=SourceView.SCHEMA;profileName=SourceView.PROFILE;extensionVersion=SourceView.EXT;}inventory.beginAnalysis();metrics.addAll(inventory.measurements);return analyze(Json.str(inventory.policy,"repository_key"),Json.str(inventory.policy,"revision"),inventory.inputs());}
    private String analysisId,workerBinding,hostBinding,unitId,rootId,snapshotId;
    public record Input(String path,byte[] bytes,String goal,boolean jsx,String base) {}
    public record Output(ObjectNode bundle,ArrayNode measurements,List<ProjectionDecoder> projections,List<WorkerSession.Result> phases,ObjectNode inputBindings,CheckedContinuation.Result checked) {
        public Output(ObjectNode bundle,ArrayNode measurements,List<ProjectionDecoder> projections,List<WorkerSession.Result> phases,ObjectNode inputBindings){this(bundle,measurements,projections,phases,inputBindings,null);}
    }
    /** CLI validation needs the complete native graph; raw transport and projection traces stay on disk. */
    Output releaseTransientTrace(Output output) {
        projections.clear();phases.clear();
        return new Output(output.bundle(),output.measurements(),List.of(),List.of(),output.inputBindings(),output.checked());
    }
    private static final class FileState {
        SourceView view;Input input;boolean primary=true;ObjectNode record,payload;SourceDocument source;String context,syntax,root,role,realm;boolean admitted=true;
    }
    public DevelopmentAnalysis(Path project,Path node) throws Exception {
        this.project=project.toAbsolutePath().normalize();worker=new WorkerSession(project,node);
        schema=Json.read(this.project.resolve("src/main/resources/contracts/rc1/javascript-bundle-0.1.0-rc1.schema.json"),1048576);
        for(JsonNode f:Json.read(this.project.resolve("src/main/resources/contracts/rc1/FAMILY_REGISTRY_RC1_EN.json"),1048576).path("family_rules"))dimensions.put(f.path("family").asText(),f.path("dimension").asText());
    }
    private ArrayNode array(String name){return (ArrayNode)bundle.path(name);}
    private ArrayNode cat(String name){return (ArrayNode)catalog.path(name);}
    private static String id(JsonNode n){return n.path("id").asText();}
    /** RC1 catalog scope includes resolution-only units, independently of programs/memberships. */
    static ArrayNode catalogSubjects(JsonNode units){
        TreeSet<String> ids=new TreeSet<>();for(JsonNode unit:units)ids.add(id(unit));
        return (ArrayNode)Json.node(ids);
    }
    private static ObjectNode with(ObjectNode id,Object... pairs){id.setAll(Json.obj(pairs));return id;}
    private ObjectNode occurrenceId(String prefix,String file,String context,String region,String family,String owner,JsonNode span) {
        return keys.record(prefix,"file",file,"context",context,"region",region,"family",family,"source_owner",owner,"start_original_byte",span.path("start_original_byte").asText(),"end_original_byte",span.path("end_original_byte").asText(),"role_ordinal","0");
    }
    static long analysisCalls;
    public Output analyze(String repositoryKey,String revision,List<Input> inputs) throws Exception {
        analysisCalls++;
        if(inputs.isEmpty())throw new IllegalArgumentException("No acquired source");
        inputs=inputs.stream().sorted(Comparator.comparing(Input::path)).toList();
        Set<String> paths=new HashSet<>();for(Input i:inputs)if(i.path().startsWith("/")||i.path().contains("\\")||Arrays.asList(i.path().split("/")).contains("..")||!paths.add(i.path().toLowerCase(Locale.ROOT)))throw new IllegalArgumentException("Unsafe or duplicate logical source path");
        workerBinding=worker.binding();hostBinding=hostBinding(project);
        ArrayNode inventory=Json.arr();inputs.stream().sorted(Comparator.comparing(Input::path)).forEach(i->inventory.add(Json.obj("path",i.path(),"kind","FILE","raw_sha256",Hashing.sha256Hex(i.bytes()))));
        if(projectInventory!=null&&projectInventory.viewMode()){inventory.removeAll();inventory.addAll(projectInventory.inventory);}
        String contentHash=Keys.hash(inventory),submoduleHash=projectInventory!=null&&projectInventory.frozen!=null?projectInventory.frozen.submoduleHash():Keys.hash(Json.arr());
        ObjectNode snapshot=with(keys.record("snapshot","repository_key",repositoryKey,"revision",revision,"content_manifest_hash",contentHash,"submodule_state_hash",submoduleHash),"repository_key",repositoryKey,"revision",revision,"content_manifest_hash",contentHash,"submodule_state_hash",submoduleHash,"requirement_refs",REQ);snapshotId=id(snapshot);
        ObjectNode unit=with(keys.record("unit","snapshot",snapshotId,"path",".","unit_kind","SCRIPT_ROOT"),"repository_snapshot_id",snapshotId,"unit_kind","SCRIPT_ROOT","module_path",".","context_ids",Json.arr(),"dependency_edges",Json.arr(),"completeness_status","INCOMPLETE","diagnostic_ids",Json.arr(),"evidence_refs",Json.arr(),"requirement_refs",REQ);unitId=id(unit);
        ObjectNode root=with(keys.record("root","unit",unitId,"path","."),"build_unit_id",unitId,"path",".","source_set_role","EXAMPLE","origin","HANDWRITTEN","ownership","FIRST_PARTY","inclusion_state","INCLUDED","requirement_refs",REQ);rootId=id(root);
        for(String name:List.of("repository_snapshots","build_units","source_roots","scope_decisions","source_files","entities","types","executables","fields","annotation_facts","lexical_facts","comment_facts","invocation_sites","relations","diagnostics","extensions"))bundle.set(name,Json.arr());
        array("repository_snapshots").add(snapshot);array("build_units").add(unit);array("source_roots").add(root);
        for(String name:List.of("contexts","syntax_profiles","resolver_profiles","memberships","dependency_edges","external_symbols","excluded_symbols","evidence","family_policies","inventory_candidates"))catalog.set(name,Json.arr());
        if(projectInventory!=null){array("build_units").removeAll();array("source_roots").removeAll();projectInventory.createUnits(snapshotId,keys,array("build_units"),array("source_roots"),cat("evidence"),array("scope_decisions"));unitId=id(array("build_units").get(0));}
        ObjectNode scientific=Json.obj("source_collection",repositoryKey,"admission_scope","Full parser scope retained; this development collection is finite and explicit","module_resolution","Exact extension-bearing relative paths in this immutable collection; no config execution","templates","Bounded JSX, Vue ordinary scripts, coherent EJS server/literal browser, Pug lexical expressions and Dust literal scripts; host/template interpretation remains partial");
        // This synchronous profile pass does not mutate scientific inventory inputs.
        var resolverComputations=projectInventory==null?null:projectInventory.computations();
        if(projectInventory!=null){scientific.put("project_policy",resolverComputations.scientificCanonical());scientific.put("module_resolution","Context-qualified ordered inventory lookup and finite binding graph; no configuration execution");scientific.put("admission_scope","Root-discovered bounded collection; data, exclusions and unacquired regions retained separately");}
        ObjectNode implementation=Json.obj("transport",schemaVersion.equals(SCHEMA)?WorkerSession.PROTOCOL:WorkerSession.VIEW_PROTOCOL,"projection",WorkerSession.PROJECTION,"worker_binding",workerBinding,"host_binding",hostBinding,"binding_precision","Conservative whole-source and dependency/runtime artifact closures");
        catalog.setAll(Json.obj("payload_kind","CONTEXT_CATALOG","schema_version",extensionVersion,"profile_id",profileName,"scientific_configuration",scientific,"implementation_configuration",implementation,"requirement_refs",REQ));
        ObjectNode resolverConfig=Json.obj("mechanism","EXPLICIT_STATIC","lookup_roots",Json.arr("."),"extension_order",Json.arr(),"package_fields",Json.arr(),"conditions",Json.arr(),"alias_rules",Json.arr(),"external_rules",Json.arr(),"dynamic_configuration","NONE","dependency_inventory_hash",Keys.hash(Json.arr()));
        ObjectNode resolver=keys.record("resolver-profile","configuration_sha256",Keys.hash(resolverConfig));resolver.setAll(resolverConfig);resolver.setAll(Json.obj("evidence_refs",Json.arr(),"requirement_refs",REQ));if(projectInventory==null)cat("resolver_profiles").add(resolver);
        long profileStart=System.nanoTime();
        Set<String> profileEvidenceIds=new HashSet<>(cat("evidence").findValuesAsText("id"));
        for(Input originalInput:inputs) for(JsonNode selectedProfile:selectedProfiles(originalInput)) {
            Input input=projectInventory==null?originalInput:new Input(originalInput.path(),originalInput.bytes(),projectInventory.goal(originalInput.path(),selectedProfile),selectedProfile.path("jsx").asBoolean(originalInput.jsx()),originalInput.base());
            if(templateHost(input.path()))input=new Input(input.path(),input.bytes(),"SCRIPT",input.jsx(),input.base());
            String selectedUnit=unitId,selectedRoot=rootId,purpose="EXAMPLE",realm=input.goal().equals("COMMONJS")?"SERVER":"BROWSER";
            ObjectNode selectedUnitRecord=unit;
            if(projectInventory!=null){selectedUnitRecord=projectInventory.units.get(input.base());selectedUnit=id(selectedUnitRecord);selectedRoot=id(projectInventory.roots.get(input.base()));purpose=projectInventory.configuration(input.path())?"CONFIGURATION":selectedProfile.path("purpose").asText("PRODUCTION");realm=selectedProfile.path("realm").asText(realm);resolver=resolverComputations.resolver(input.path(),selectedProfile,keys,cat("evidence"),profileEvidenceIds);if(!cat("resolver_profiles").findValuesAsText("id").contains(id(resolver)))cat("resolver_profiles").add(resolver);}
            if(templateHost(input.path()))realm=selectedProfile.path("container_browser").asBoolean()?"BROWSER":"SERVER";
            String profileKey=input.goal()+":"+input.jsx();
            ObjectNode sp=syntax.get(profileKey);
            if(sp==null) {
                ObjectNode config=Json.obj("parse_goal",input.goal(),"jsx",input.jsx(),"strictness",input.goal().equals("MODULE")?"STRICT":"SOURCE_DIRECTED","commonjs_top_level_return",input.goal().equals("COMMONJS"),"language_features",Json.arr("ECMASCRIPT_BABEL_8"),"unsupported_features",Json.arr("TYPESCRIPT","FLOW","DECORATORS"),"configuration_execution",false,"frontend_binding",workerBinding,"recovery_policy","PRESERVE_AND_ACCOUNT");
                sp=keys.record("syntax-profile","configuration_sha256",Keys.hash(config));sp.setAll(config);sp.setAll(Json.obj("evidence_refs",Json.arr(),"requirement_refs",REQ));syntax.put(profileKey,sp);cat("syntax_profiles").add(sp);
            }
            ObjectNode context=internContext(contexts,keys,selectedUnit,realm,purpose,input.base(),sp,resolver);
            if(!cat("contexts").findValuesAsText("id").contains(id(context))) {
                if(projectInventory!=null)projectInventory.contextDiagnostics(context,resolver,array("diagnostics"),keys);cat("contexts").add(context);((ArrayNode)selectedUnitRecord.path("context_ids")).add(id(context));
            }
            FileState state=new FileState();state.input=input;state.context=id(context);state.syntax=id(sp);state.root=selectedRoot;state.role=purpose;state.realm=realm;state.admitted=projectInventory==null||projectInventory.admitted(input.path());
            ObjectNode file=keys.record("file","snapshot",snapshotId,"path",input.path());state.view=projectInventory==null?null:projectInventory.sourceViews.get(input.path());if(state.view!=null&&state.view.descriptor.path("mode").asText().equals("WHOLE"))state.view=null;try{state.source=state.view==null?SourceDocument.decode(id(file),input.bytes(),"UTF-8"):state.view.document(id(file));}catch(org.jsparser.source.SourceDecodingException failure){if(projectInventory==null)throw failure;state.admitted=false;}
            file.setAll(Json.obj("source_root_id",selectedRoot,"path",input.path(),"source_set_role",purpose,"origin","HANDWRITTEN","ownership","FIRST_PARTY","component_role","UNKNOWN","inclusion_state","INCLUDED","parse_status","NOT_ATTEMPTED","diagnostic_ids",Json.arr(),"requirement_refs",REQ,"acquisition_status","ACQUIRED","decode_status",state.source==null?"FAILED":"DECODED","region_ids",Json.arr(),"original_hash",Hashing.sha256Hex(input.bytes()),"original_byte_length",input.bytes().length,"original_content_base64",Base64.getEncoder().encodeToString(input.bytes())));if(state.source!=null)file.setAll(Json.obj("encoding","UTF-8","canonical_utf8_length",state.source.canonicalUtf8Bytes().length,"canonical_utf8_text",state.source.text()));if(projectInventory!=null){file.put("origin",projectInventory.provenance(input.path(),"origin"));file.put("ownership",projectInventory.provenance(input.path(),"ownership"));if(projectInventory.excluded(input.path()))file.put("inclusion_state","EXCLUDED");}state.record=file;if(!files.containsKey(input.path()))array("source_files").add(file);
            if(state.view!=null){file.remove("original_content_base64");file.put("acquisition_status","VIEW_ACQUIRED");file.set("source_view",state.view.descriptor);file.set("original_hash",state.view.descriptor.path("original_sha256"));file.set("original_byte_length",state.view.descriptor.path("original_byte_length"));}
            ObjectNode payload=Json.obj("payload_kind","SOURCE_SEMANTICS","schema_version",extensionVersion,"profile_id",profileName,"source_file_id",id(file),"container_coverage",container(input.path())?"PARTIAL":"NOT_APPLICABLE","requirement_refs",REQ,
                    "generated_source_provenance",Json.obj("generator_execution",false,"origin","HANDWRITTEN","ownership","FIRST_PARTY","producer_evidence_refs",Json.arr(),"expected_unmaterialized_targets",Json.arr(),"enumeration_completeness","NOT_APPLICABLE","diagnostic_ids",Json.arr(),"requirement_refs",REQ));
            if(projectInventory!=null)((ObjectNode)payload.path("generated_source_provenance")).setAll(Json.obj("origin",projectInventory.provenance(input.path(),"origin"),"ownership",projectInventory.provenance(input.path(),"ownership")));
            for(String name:List.of("regions","source_maps","parse_units","scopes","bindings","declarations","patterns","references","captures","ordered_sequences","array_elements","property_occurrences","module_occurrences","structural_relations","literals","native_candidate_universe","coverage_families"))payload.set(name,Json.arr());state.payload=payload;if(files.containsKey(input.path())){FileState primary=files.get(input.path());state.primary=false;state.record=primary.record;state.payload=primary.payload;state.source=primary.source;if(files.values().stream().anyMatch(f->f.record==state.record&&f.context.equals(state.context)))throw new IllegalArgumentException("DUPLICATE_MEMBERSHIP_CONTEXT");files.put(input.path()+"|"+state.context,state);}else files.put(input.path(),state);
        }
        metrics.add(Json.obj("phase","host_decode_admission_profiles","elapsed_ns",System.nanoTime()-profileStart,"contexts",cat("contexts").size(),"files",array("source_files").size()));
        if(projectInventory!=null)projectInventory.dependencies(catalog,array("diagnostics"),keys);
        ObjectNode env=Json.obj("context_ids",sortedIds(cat("contexts")),"source_hashes",inputs.stream().map(i->Hashing.sha256Hex(i.bytes())).sorted().distinct().toList(),"generated_output_hashes",Json.arr(),"frontend_artifacts",Json.arr(workerBinding),"resolver_artifacts",Json.arr(hostBinding),"decoder_profile","STRICT_UTF8_BOM_AWARE_V1","coordinate_profile",schemaVersion.equals(SCHEMA)?"ORIGINAL_BYTES_SCALAR_COLUMNS_V1":"ORIGINAL_BYTES_SELECTED_UTF8_SCALAR_COLUMNS_V1","completeness_status","COMPLETE","diagnostic_ids",Json.arr());
        ObjectNode envInputs=env.deepCopy();envInputs.remove(List.of("completeness_status","diagnostic_ids"));String environmentHash=Keys.hash(envInputs);env.put("environment_hash",environmentHash);for(JsonNode u:array("build_units"))((ObjectNode)u).put("environment_hash",environmentHash);
        String sciHash=Keys.hash(scientific),implHash=Keys.hash(implementation),scopeHash=Keys.hash(inventory);
        analysisId=keys.id("analysis","schema_version",schemaVersion,"identity_version","javascript-id-v1-rc1","profile_id",profileName,"scientific_config_hash",sciHash,"implementation_config_hash",implHash,"scope_manifest_hash",scopeHash,"environment_hash",environmentHash);
        bundle.set("analysis",Json.obj("analysis_id",analysisId,"schema_version",schemaVersion,"identity_version","javascript-id-v1-rc1","requested_mode","FULL","achieved_mode","DEGRADED","scientific_config_hash",sciHash,"implementation_config_hash",implHash,"scope_manifest_hash",scopeHash,"semantic_environment",env,"active_requirements",REQ,"active_profiles",Json.arr(profileName)));catalog.put("base_analysis_id",analysisId);
        for(FileState f:files.values())f.payload.put("base_analysis_id",analysisId);
        ArrayNode processInputs=Json.arr();for(FileState f:files.values())processInputs.add(Json.obj("file_id",id(f.record),"context_id",f.context));
        processAccounting=ProcessAccounting.declare(processInputs,hostBinding);
        long constructionStart=System.nanoTime();extract();long extractElapsed=System.nanoTime()-constructionStart;
        metrics.add(Json.obj("phase","host_extraction_projection","elapsed_ns",Math.max(0,extractElapsed-phases.stream().mapToLong(p->p.elapsedMs()*1_000_000).sum())));
        long workersBefore=phases.stream().mapToLong(p->p.elapsedMs()*1_000_000).sum();constructionStart=System.nanoTime();analyzeUnits();
        metrics.add(Json.obj("phase","host_semantic_construction","elapsed_ns",Math.max(0,System.nanoTime()-constructionStart-(phases.stream().mapToLong(p->p.elapsedMs()*1_000_000).sum()-workersBefore))));
        ResourceLimits.progress("semantic_construction_complete",inputs.size());
        try(var graphScope=graph==null?null:graph.activate()) {
        // Additional memberships share the primary physical file's payload.
        // Selecting primaries avoids recursively hashing every staged payload.
        long resolveStart=System.nanoTime();new NativeResolver(bundle,catalog,files.values().stream().filter(f->f.primary).map(f->f.payload).toList(),keys,projectInventory).resolve();metrics.add(Json.obj("phase","host_resolution","elapsed_ns",System.nanoTime()-resolveStart));
        ResourceLimits.progress("resolution_complete",inputs.size());
        long finalStart=System.nanoTime();finishCoverageAndExtensions();
        ObjectNode bindings=Json.obj("inventory",inventory,"scientific_configuration",scientific,"implementation_configuration",implementation,"environment_inputs",envInputs,"snapshot_scope","Exactly the declared source collection; no full subject-tree snapshot or benchmark pin is claimed");
        if(projectInventory!=null)bindings.set("project_inventory",projectInventory.ledger);
        if(projectInventory!=null&&projectInventory.frozen!=null){bindings.set("frozen_tree_custody",projectInventory.frozen.manifest);bindings.set("submodule_records",projectInventory.frozen.submodules());bindings.put("snapshot_scope","Complete adopted frozen tree metadata and verified mandatory source/configuration bytes; scientific source collection is the exact semantic_input subset. Metadata-only assets remain uninspected.");}
        metrics.add(Json.obj("phase","coverage_attachment","elapsed_ns",System.nanoTime()-finalStart));
        if(recoveryPath!=null&&!bundle.path("entities").isEmpty()){
            finalStart=System.nanoTime();Json.Written saved=RecoverySnapshot.save(project,recoveryPath,bundle,bindings,metrics,processAccounting,recoveryRequest,schema);
            metrics.add(Json.obj("phase","early_recovery_snapshot","elapsed_ns",System.nanoTime()-finalStart,"logical_bytes_written",saved.bytes(),"status",RecoverySnapshot.STATUS,"path",recoveryPath.toString()));
        }
        RecoverySnapshot.finalizePending(bundle,metrics);
        ResourceLimits.progress("finalization_complete",inputs.size());
        CheckedContinuation.Result checked=null;
        if(!bundle.path("entities").isEmpty()) {
            checked=CheckedContinuation.validateAndComplete(bundle,schema,processAccounting,null,projectInventory,metrics);
        }
        if(graph!=null){graph.snapshot();metrics.add(graph.metrics());}
        return new Output(bundle,metrics,List.copyOf(projections),List.copyOf(phases),bindings,checked);
        }
    }
    static ObjectNode internContext(Map<String,ObjectNode> contexts,Keys keys,String unit,String realm,String purpose,String base,JsonNode syntax,JsonNode resolver) {
        ObjectNode identity=keys.record("context","unit",unit,"realm",realm,"purpose",purpose,"configuration_base",base,"resolution_base",base,"syntax_profile",id(syntax),"resolver_profile",id(resolver));
        return contexts.computeIfAbsent(id(identity),ignored->with(identity,"build_unit_id",unit,"realm",realm,"purpose",purpose,"configuration_base",base,"resolution_base",base,"syntax_profile_id",id(syntax),"resolver_profile_id",id(resolver),"config_evidence_refs",resolver.path("evidence_refs"),"runtime_constraints",Json.arr("SUBJECT_NOT_EXECUTED"),"configuration_status","EXPLICIT_PROFILE","diagnostic_ids",Json.arr(),"requirement_refs",REQ));
    }
    private static boolean container(String path){return path.matches(".*\\.(vue|ejs|pug|dust|html)$");}
    private static boolean templateHost(String path){return path.matches(".*\\.(ejs|pug|dust|html)$");}
    private List<JsonNode> selectedProfiles(Input input) {
        List<JsonNode> selected=new ArrayList<>(projectInventory==null?List.of(Json.obj()):projectInventory.profilesFor(input.path()));
        if(projectInventory==null&&input.path().matches(".*\\.(ejs|dust|html)$"))for(JsonNode profile:List.copyOf(selected)){ObjectNode browser=((ObjectNode)profile).deepCopy();browser.put("container_browser",true);selected.add(browser);}
        return selected;
    }
    private boolean regionContext(FileState file,JsonNode region) {
        if(!templateHost(file.input.path()))return true;
        return region.path("region_role").asText().equals("BROWSER_SCRIPT")==file.realm.equals("BROWSER");
    }
    private void extract() throws Exception {
        List<WorkerSession.Input> containers=new ArrayList<>();for(var entry:files.entrySet())if(entry.getValue().admitted&&container(entry.getValue().input.path())){FileState f=entry.getValue();containers.add(new WorkerSession.Input(entry.getKey(),id(f.record),f.context,id(f.record),id(f.record),f.source.text(),f.input.goal(),f.input.jsx(),f.source.originalBytes(),0));}
        if(!containers.isEmpty()) {
            var result=worker.run("EXTRACT","SEMANTIC",containers);phases.add(result);measure(result);
            for(var input:containers) {
                FileState f=files.get(input.key());var p=new ProjectionDecoder(f.source,f.context,id(f.record),id(f.record),0,f.source.text().length(),keys,schema.path("$defs"),Set.of(id(f.record),f.context),lines(result,input.key()));p.decode(!retainTrace);
                long regionCount=p.kinds.values().stream().filter(k->k.equals("REGION_PROPOSAL")).count();if(regionCount!=p.blocks.size())throw new IllegalArgumentException("INDEPENDENT_BLOCK_CLOSURE");
                for(var e:p.values.entrySet()) {
                    String kind=p.kinds.get(e.getKey());ObjectNode v=e.getValue();
                    if(kind.equals("REGION_PROPOSAL")) {
                        if(p.blocks.stream().noneMatch(b->p.publicSpan(Json.obj("local_span",Json.obj("start_utf16",b.path("start_utf16"),"end_utf16",b.path("end_utf16")))).equals(v.path("content_span"))))throw new IllegalArgumentException("WRONG_REGION_OFFSET");
                        if(!regionContext(f,v))v.set("context_ids",Json.arr());
                        ObjectNode existing=null;for(JsonNode r:f.payload.path("regions"))if(id(r).equals(id(v)))existing=(ObjectNode)r;
                        if(existing==null){((ArrayNode)f.payload.path("regions")).add(v);((ArrayNode)f.record.path("region_ids")).add(id(v));}
                        else for(JsonNode c:v.path("context_ids"))if(!existing.path("context_ids").findValuesAsText("id").contains(c.asText())&& !Json.canonical(existing.path("context_ids")).contains(c.asText()))((ArrayNode)existing.path("context_ids")).add(c);
                    } else if(kind.equals("MAP_PROPOSAL")){verifyMap(v,f.source);String rid=v.path("region_ids").get(0).asText();JsonNode region=p.values.values().stream().filter(r->id(r).equals(rid)).findFirst().orElseThrow();if(regionContext(f,region))((ArrayNode)f.payload.path("source_maps")).add(v);}
                    else if(kind.equals("EVIDENCE"))cat("evidence").add(v);
                    else if(kind.equals("DIAGNOSTIC")){array("diagnostics").add(v);((ArrayNode)f.record.path("diagnostic_ids")).add(v.path("diagnostic_id"));}
                }
            }
        }
        for(FileState f:files.values())if(f.primary&&f.admitted&&!container(f.input.path())) {
            JsonNode sp=ProjectionDecoder.spanNode(f.source.coordinates().spanFromUtf16(id(f.record),0,f.source.text().length()));
            ObjectNode r=with(keys.record("region","file",id(f.record),"container_kind","PLAIN","language",f.input.jsx()?"JSX":"JAVASCRIPT","region_role","WHOLE_SOURCE","region_form","CONTIGUOUS","source_anchor",Json.canonical(Json.arr(Json.arr(sp.path("start_original_byte"),sp.path("end_original_byte")))),"extractor_binding","host-identity:"+hostBinding),"file_id",id(f.record),"container_kind","PLAIN","language",f.input.jsx()?"JSX":"JAVASCRIPT","region_role","WHOLE_SOURCE","region_form","CONTIGUOUS","context_ids",Json.arr(f.context),"admission","INCLUDED","content_span",sp,"scope_decision_ids",Json.arr(),"diagnostic_ids",Json.arr(),"requirement_refs",REQ,"extractor_binding","host-identity:"+hostBinding);
            if(f.view!=null){
                ArrayNode parts=Json.arr();for(JsonNode c:f.view.descriptor.path("chunks"))parts.add(ProjectionDecoder.spanNode(f.source.coordinates().spanFromUtf16(id(f.record),c.path("admitted_start_utf16").asInt(),c.path("admitted_end_utf16").asInt())));
                r.put("region_form","COMPOSITE");r.set("content_segments",parts);
                r.setAll(keys.record("region","file",id(f.record),"container_kind","PLAIN","language",f.input.jsx()?"JSX":"JAVASCRIPT","region_role","WHOLE_SOURCE","region_form","COMPOSITE","source_anchor",Keys.hash(parts),"extractor_binding","source-view-v1:"+f.view.descriptor.path("view_sha256").asText()));
                r.put("extractor_binding","source-view-v1:"+f.view.descriptor.path("view_sha256").asText());
                ((ArrayNode)f.payload.path("source_maps")).add(f.view.map(id(f.record),f.context,id(r),keys,f.source));
            }
            for(FileState other:files.values())if(other!=f&&other.record==f.record)((ArrayNode)r.path("context_ids")).add(other.context);
            ((ArrayNode)f.payload.path("regions")).add(r);((ArrayNode)f.record.path("region_ids")).add(id(r));
        }
    }
    private void analyzeUnits() throws Exception {
        List<WorkerSession.Input> inputs=new ArrayList<>();Map<String,FileState> selected=new HashMap<>();Map<String,Integer> offsets=new HashMap<>();
        for(FileState f:files.values())for(JsonNode region:f.payload.path("regions"))if(region.path("admission").asText().equals("INCLUDED")&&NativeFinalization.strings(region.path("context_ids")).contains(f.context)) {
            JsonNode sourceMap=null;String mapId="<none>";for(JsonNode m:f.payload.path("source_maps"))if(m.path("region_ids").get(0).asText().equals(id(region))&&m.path("context_id").asText().equals(f.context)){mapId=id(m);sourceMap=m;}
            ObjectNode pu=with(keys.record("parse-unit","file",id(f.record),"context",f.context,"syntax_profile",f.syntax,"regions",Json.canonical(Json.arr(id(region))),"source_map_or_none",mapId),"file_id",id(f.record),"context_id",f.context,"region_ids",Json.arr(id(region)),"syntax_profile_id",f.syntax,"parse_status","NOT_ATTEMPTED","diagnostic_ids",Json.arr(),"coverage_complete",false,"requirement_refs",REQ);
            if(!mapId.equals("<none>"))pu.put("source_map_id",mapId);((ArrayNode)f.payload.path("parse_units")).add(pu);
            int start=f.source.coordinates().utf16OffsetFromUtf8(region.path("content_span").path("start_utf8_byte").asInt()),end=f.source.coordinates().utf16OffsetFromUtf8(region.path("content_span").path("end_utf8_byte").asInt());
            String key=f.input.path()+"@"+start+"@"+f.context;inputs.add(new WorkerSession.Input(key,id(f.record),f.context,id(region),id(pu),sourceMap==null?f.source.text().substring(start,end):sourceMap.path("virtual_text").asText(),f.input.goal(),f.input.jsx(),f.source.originalBytes(),start,sourceMap,f.view==null?null:f.view.descriptor));selected.put(key,f);offsets.put(key,start);
        }
        ResourceLimits.progress("native_units_declared",inputs.size());
        if(inputs.isEmpty()){finalizeFileParseStatuses();return;}
        long completedUnits=0;
        int batchUnits=ResourceLimits.integer("worker_batch_units",128);
        for(int batchStart=0;batchStart<inputs.size();batchStart+=Math.min(batchUnits,inputs.size()-batchStart)) {
        List<WorkerSession.Input> batch=inputs.subList(batchStart,batchStart+Math.min(batchUnits,inputs.size()-batchStart));
        var result=worker.run("ANALYZE_UNIT","SEMANTIC",batch);phases.add(result);measure(result);
        for(var input:batch) {
            FileState f=selected.get(input.key());Set<String> allowed=Set.of(input.fileId(),input.contextId(),input.regionId(),input.parseUnitId());
            var p=new ProjectionDecoder(f.source,f.context,input.regionId(),input.parseUnitId(),offsets.get(input.key()),input.text().length(),keys,schema.path("$defs"),allowed,lines(result,input.key()));if(input.sourceMap()!=null)p.mapped(input.sourceMap());p.decode(!retainTrace);
            var closure=CandidateClosure.close(p,keys,dimensions);if(graph!=null)closure=graph.stage(p,closure);if(retainTrace)projections.add(p);events.addAll(closure.events());((ArrayNode)f.payload.path("native_candidate_universe")).addAll(closure.candidates());
            for(var entry:p.values.entrySet())place(f,p.kinds.get(entry.getKey()),entry.getValue());
            JsonNode completion=result.completion().path("units");
            String parseStatus="";for(JsonNode u:completion)if(u.path("unit_key").asText().equals(input.key()))parseStatus=u.path("parse_outcome").asText();
            for(JsonNode pu:f.payload.path("parse_units"))if(id(pu).equals(input.parseUnitId())) {
                ObjectNode unit=(ObjectNode)pu;unit.put("parse_status",parseStatus);
                List<ObjectNode> programs=p.values.entrySet().stream().filter(e->p.kinds.get(e.getKey()).equals("ENTITY")&&e.getValue().path("kind").asText().equals("PROGRAM")).map(Map.Entry::getValue).toList();
                boolean parsed=Set.of("PARSED_FULL","PARSED_PARTIAL").contains(parseStatus);
                if(programs.size()!=(parsed?1:0))throw new IllegalArgumentException("PARSE_PROGRAM_MISMATCH");
                if(parsed)unit.put("program_entity_id",id(programs.getFirst()));
                unit.put("coverage_complete",parsed&&closure.explicitlyDropped()==0);
                for(var e:p.values.entrySet())if(p.kinds.get(e.getKey()).equals("DIAGNOSTIC")) {
                    String diagnostic=e.getValue().path("diagnostic_id").asText();
                    ((ArrayNode)unit.path("diagnostic_ids")).add(diagnostic);((ArrayNode)f.record.path("diagnostic_ids")).add(diagnostic);
                    for(JsonNode r:f.payload.path("regions"))if(id(r).equals(input.regionId()))((ArrayNode)r.path("diagnostic_ids")).add(diagnostic);
                }
            }
            ResourceLimits.progress("closed_unit",++completedUnits);
        }
        if(!retainTrace)phases.set(phases.size()-1,new WorkerSession.Result(result.job(),result.request(),result.completion(),List.of(),result.elapsedMs(),result.handoffReadNs()));
        if(graph!=null)graph.snapshot();
        }
        finalizeFileParseStatuses();
    }
    private void finalizeFileParseStatuses() {
        for(FileState f:files.values()) if(f.primary){
            f.record.put("parse_status",NativeValidation.aggregateParseStatus(f.payload.path("parse_units")));
            if(f.payload.path("parse_units").isEmpty()) {
                ObjectNode parameters=Json.obj("reason","No admitted native JavaScript regions; container inventory retained");
                String diagnostic=keys.id("diagnostic","code","JS-NATIVE-NOT-ATTEMPTED","category","COVERAGE","stage","PARSE","context_or_none",f.context,"region_or_none","<none>","source_anchor",Json.canonical(Json.arr(id(f.record))),"parameters",Json.canonical(parameters),"related_facts",Json.canonical(Json.arr(id(f.record))));
                array("diagnostics").add(Json.obj("diagnostic_id",diagnostic,"code","JS-NATIVE-NOT-ATTEMPTED","category","COVERAGE","severity","WARNING","stage","PARSE","context_id",f.context,"parameters",parameters,"related_fact_ids",Json.arr(id(f.record)),"disposition","FILE_PARTIAL","requirement_refs",REQ,"evidence_refs",Json.arr()));
                ((ArrayNode)f.record.path("diagnostic_ids")).add(diagnostic);
            }
        }
    }
    private void place(FileState f,String kind,ObjectNode v) {
        String root=switch(kind){case "ENTITY"->"entities";case "TYPE_DETAIL"->"types";case "EXECUTABLE_DETAIL"->"executables";case "FIELD_DETAIL"->"fields";case "LEXICAL_FACT"->"lexical_facts";case "COMMENT_FACT"->"comment_facts";case "INVOCATION_SITE"->"invocation_sites";case "SOURCE_RELATION"->"relations";case "DIAGNOSTIC"->"diagnostics";default->null;};
        if(root!=null){array(root).add(v);return;}if(kind.equals("EVIDENCE")){cat("evidence").add(v);return;}
        String key=switch(kind){case "SCOPE_DETAIL"->"scopes";case "BINDING_DETAIL"->"bindings";case "DECLARATION"->"declarations";case "PATTERN"->"patterns";case "REFERENCE"->"references";case "CAPTURE"->"captures";case "ORDERED_SEQUENCE"->"ordered_sequences";case "ARRAY_ELEMENT"->"array_elements";case "PROPERTY_OCCURRENCE"->"property_occurrences";case "MODULE_OCCURRENCE"->"module_occurrences";case "STRUCTURAL_RELATION"->"structural_relations";case "LITERAL"->"literals";default->throw new IllegalArgumentException(kind);};((ArrayNode)f.payload.path(key)).add(v);
    }
    private void measure(WorkerSession.Result r){metrics.add(Json.obj("phase",r.request().path("phase"),"worker",r.completion().path("measurements"),"host_phase_elapsed_ms",r.elapsedMs(),"handoff_read_ns",r.handoffReadNs()));}
    private static List<JsonNode> lines(WorkerSession.Result r,String key){return WorkerSession.unitLines(r,key);}
    public static void verifyMap(JsonNode map,SourceDocument source) {
        String text=map.path("virtual_text").asText();if(text.length()!=map.path("virtual_utf16_length").asInt()||!Hashing.sha256Hex(text).equals(map.path("virtual_text_sha256").asText()))throw new IllegalArgumentException("MAP_TEXT_BINDING");int cursor=0,originalEnd=-1;
        for(JsonNode segment:map.path("segments")) {
            int start=segment.path("virtual_start_utf16").asInt(),end=segment.path("virtual_end_utf16").asInt();if(start!=cursor||end<start||end>text.length())throw new IllegalArgumentException("MAP_PARTITION");
            if(segment.path("kind").asText().equals("SYNTHETIC")){if(segment.has("source_span")||segment.path("reason_code").asText().isBlank())throw new IllegalArgumentException("MAP_SYNTHETIC_REASON");cursor=end;continue;}if(!segment.path("kind").asText().equals("SOURCE"))throw new IllegalArgumentException("MAP_SEGMENT_KIND");JsonNode span=segment.path("source_span");
            int a=source.coordinates().utf16OffsetFromUtf8(span.path("start_utf8_byte").asInt()),b=source.coordinates().utf16OffsetFromUtf8(span.path("end_utf8_byte").asInt());
            if(a<originalEnd)throw new IllegalArgumentException("MAP_SOURCE_ORDER");originalEnd=b;
            if(!Json.canonical(ProjectionDecoder.spanNode(source.coordinates().spanFromUtf16(source.fileId(),a,b))).equals(Json.canonical(span))||!text.substring(start,end).equals(source.text().substring(a,b)))throw new IllegalArgumentException("MAP_SOURCE_COPY");cursor=end;
        }
        if(cursor!=text.length())throw new IllegalArgumentException("MAP_GAP");
    }
    private void finishCoverageAndExtensions() {
        try(var progress=WorkProgress.begin("coverage_extensions",files.values().stream().filter(f->f.primary).count())){
        Map<String,List<JsonNode>> entitiesByFile=new HashMap<>();for(JsonNode e:array("entities"))entitiesByFile.computeIfAbsent(e.path("file_id").asText(),ignored->new NodeHandles()).add(e);
        Set<String> unsupportedFiles=new HashSet<>();for(JsonNode d:array("diagnostics"))if(d.path("code").asText().equals("JS-UNSUPPORTED-SURFACE"))unsupportedFiles.add(d.path("location").path("file_id").asText());
        Set<String> scopeDecisionIds=new HashSet<>();for(JsonNode d:array("scope_decisions"))scopeDecisionIds.add(id(d));
        for(var family:dimensions.entrySet())cat("family_policies").add(Json.obj("family",family.getKey(),"applicability",family.getKey().equals("JAVA.ANNOTATION")?"NOT_APPLICABLE":"APPLICABLE","minimum_obligation",family.getKey().equals("JAVA.ANNOTATION")?"NONE":"REQUIRED","reason_code",family.getKey().equals("JAVA.ANNOTATION")?"ORDINARY_JAVASCRIPT":"RETAINED_RC1_OBLIGATION","requirement_refs",REQ));
        for(FileState f:files.values()) if(f.primary){
            String ev=sourceEvidence(f,"Explicitly selected source collection member; original bytes preserved",null);
            // Keep candidate indexing local to this physical file and preserve encounter order.
            Map<String,Map<String,List<JsonNode>>> nativeByContext=new HashMap<>();for(JsonNode c:f.payload.path("native_candidate_universe"))nativeByContext.computeIfAbsent(c.path("context_id").asText(),ignored->new HashMap<>()).computeIfAbsent(c.path("family").asText(),ignored->new NodeHandles()).add(c);
            
            for(FileState member:files.values())if(member.record==f.record){
            FileState contextFile=member;
            String sd=scopeDecision(contextFile,id(f.record),"SOURCE_FILE",null,ev,scopeDecisionIds);scopeDecision(contextFile,contextFile.root,"SOURCE_ROOT",null,ev,scopeDecisionIds);
            for(JsonNode r:f.payload.path("regions")){String d=scopeDecision(contextFile,id(r),"SOURCE_REGION",id(r),ev,scopeDecisionIds);((ArrayNode)r.path("scope_decision_ids")).add(d);}
            ArrayNode admitted=Json.arr();for(JsonNode r:f.payload.path("regions"))if(r.path("admission").asText().equals("INCLUDED")&&NativeFinalization.strings(r.path("context_ids")).contains(contextFile.context))admitted.add(id(r));
            ObjectNode membership=with(keys.record("membership","file",id(f.record),"root",contextFile.root,"context",contextFile.context,"role",contextFile.role,"regions",Json.canonical(admitted)),"file_id",id(f.record),"source_root_id",contextFile.root,"context_id",contextFile.context,"region_ids",admitted,"source_set_role",contextFile.role,"inclusion_state",f.record.path("inclusion_state"),"scope_decision_id",sd,"requirement_refs",REQ);cat("memberships").add(membership);
            List<JsonNode> inventoryForMembership=new ArrayList<>();inventoryForMembership.add(inventoryCandidate(contextFile,"JS.FILE",id(f.record),null,"REGION_INVENTORY",null));
            for(JsonNode r:f.payload.path("regions"))inventoryForMembership.add(inventoryCandidate(contextFile,"JS.REGION",id(r),r.path("content_span"),"REGION_INVENTORY",null));
            inventoryForMembership.add(inventoryCandidate(contextFile,"JS.SCOPE_DECISION",sd,null,"REGION_INVENTORY",null));
            for(var family:dimensions.entrySet()) {
                if(family.getValue().equals("NOT_APPLICABLE"))continue;ArrayNode observed=Json.arr(),factIds=Json.arr();boolean incomplete=false;
                for(JsonNode c:nativeByContext.getOrDefault(contextFile.context,Map.of()).getOrDefault(family.getKey(),List.of())){observed.add(id(c));for(JsonNode fact:c.path("output_fact_ids"))factIds.add(fact);if(c.path("output_fact_ids").isEmpty())incomplete=true;}
                for(JsonNode c:inventoryForMembership)if(c.path("family").asText().equals(family.getKey())){observed.add(id(c));for(JsonNode fact:c.path("output_fact_ids"))factIds.add(fact);if(c.path("output_fact_ids").isEmpty())incomplete=true;}
                boolean process=Set.of("JS.NORMALIZATION","JS.VALIDATION").contains(family.getKey());
                boolean unsupported=unsupportedFiles.contains(id(f.record));
                boolean parseIncomplete=!f.record.path("parse_status").asText().equals("PARSED_FULL");
                unsupported=unsupported||parseIncomplete;
                boolean sourceFamily=!Set.of("JS.FILE","JS.REGION","JS.SCOPE_DECISION").contains(family.getKey());incomplete=incomplete||unsupported&&sourceFamily&&!process;
                ((ArrayNode)f.payload.path("coverage_families")).add(Json.obj("family",family.getKey(),"context_id",contextFile.context,"region_ids",admitted,"applicability","APPLICABLE","denominator_status",incomplete?"PARTIAL":"OBSERVED_COMPLETE","observed_candidate_ids",observed,"unobservable_region_ids",unsupported&&sourceFamily?admitted:Json.arr(),"expected_output_fact_ids",distinctSorted(factIds),"closure_status",incomplete?"EXPLICITLY_INCOMPLETE":"EXACT","reason_code",incomplete?"EXPLICIT_NATIVE_LOSS":"INDEPENDENT_SELECTED_SOURCE_UNIVERSE","requirement_refs",REQ));
            }
            }
            progress.add(1);String ext=extension(f.payload,Json.arr(id(f.record)));for(JsonNode e:entitiesByFile.getOrDefault(id(f.record),List.of()))((ArrayNode)e.path("extension_refs")).add(ext);
        }
        extension(catalog,catalogSubjects(array("build_units")));
        ObjectNode buckets=Json.obj();for(JsonNode e:events){String state=e.path("terminal_state").asText();buckets.put(state,buckets.path(state).asInt()+1);}
        int unknown=0;for(FileState f:files.values())if(f.primary)for(JsonNode family:f.payload.path("coverage_families"))if(!family.path("unobservable_region_ids").isEmpty())unknown++;
        bundle.set("coverage",Json.obj("contract_version","javascript-coverage-0.1.0-rc1","observed_candidates",events.size(),"terminal_candidates",events.size(),"terminal_buckets",buckets,"unobservable_denominators",unknown,"conserved",true,"events",events,"denominator_definitions",Json.obj("selected_source","Independent keyed observations of implemented surfaces in the declared source collection; source losses remain explicit; NORMALIZATION and VALIDATION are a separate declared process universe"),"conservation_checks",Json.obj("keyed_occurrence_joins",true),"silent_loss_count",0,"invariant_status","SATISFIED","requirement_refs",REQ));progress.complete();
    }
    }
    private ObjectNode inventoryCandidate(FileState f,String family,String anchor,JsonNode span,String basis,String deferredDiagnostic) {
        String key=keys.record("candidate","family",family,"input_anchor",anchor,"context",f.context).path("semantic_key").asText();ObjectNode c=keys.record("candidate","dimension",dimensions.get(family),"family",family,"source_key",key);
        ArrayNode outputs=deferredDiagnostic==null?Json.arr(anchor):Json.arr();c.setAll(Json.obj("family",family,"source_key",key,"candidate_sha256",Hashing.sha256Hex(c.path("semantic_key").asText()),"observation_basis",basis,"output_fact_ids",outputs,"requirement_refs",REQ,"file_id",id(f.record),"context_id",f.context));if(span!=null)c.set("span",span);cat("inventory_candidates").add(c);
        ObjectNode event=Json.obj("candidate",Json.obj("dimension",dimensions.get(family),"kind",family,"source_key",key),"candidate_id",id(c),"output_fact_ids",outputs,"terminal_state",deferredDiagnostic==null?"EMITTED":"NOT_ATTEMPTED","diagnostic_ids",deferredDiagnostic==null?Json.arr():Json.arr(deferredDiagnostic));if(deferredDiagnostic!=null)event.put("cause_code","FULL_RC1_PROCESS_QUALIFICATION_INCOMPLETE");events.add(event);
        return c;
    }
    private String extension(ObjectNode payload,ArrayNode subjects){String id=keys.id("extension","analysis",analysisId,"payload_kind",payload.path("payload_kind").asText(),"subject_ids",Json.canonical(subjects));ObjectNode wrapper=Json.obj("id",id,"namespace","javascript.staticsemantics","version",schemaVersion.equals(SCHEMA)?"0.1.0-rc1":"source-view-1","profile_id",profileName,"required_semantics",true,"subjects",subjects,"provenance","Native development analysis; "+(schemaVersion.equals(SCHEMA)?WorkerSession.PROTOCOL:WorkerSession.VIEW_PROTOCOL),"requirement_refs",REQ);wrapper.set("payload",payload);array("extensions").add(wrapper);return id;}
    private String sourceEvidence(FileState f,String description,JsonNode span) {ObjectNode e=keys.record("evidence","evidence_kind","SOURCE","input_anchor",Json.canonical(Json.arr(id(f.record))),"rule_or_none","SOURCE_COLLECTION_R3","occurrence_ordinal","0");e.setAll(Json.obj("kind","SOURCE","description",description,"input_ids",Json.arr(id(f.record)),"diagnostic_ids",Json.arr(),"requirement_refs",REQ,"rule_id","SOURCE_COLLECTION_R3"));cat("evidence").add(e);return id(e);}
    private String scopeDecision(FileState f,String subject,String kind,String region,String evidence,Set<String> scopeDecisionIds) {
        ObjectNode d=keys.record("scope-decision","subject",subject,"subject_kind",kind,"context_or_none",f.context,"region_or_none",region==null?"<none>":region,"decision_role",f.role);
        if(!scopeDecisionIds.add(id(d)))return id(d);
        String inclusion=f.record.path("inclusion_state").asText(),reason=f.admitted?"Explicit source collection; later full intake remains deferred":"Data-only inventory or explicit exclusion; no JavaScript program asserted";
        if(region!=null)for(JsonNode r:f.payload.path("regions"))if(id(r).equals(region)&&!r.path("admission").asText().equals("INCLUDED")) {
            inclusion=r.path("admission").asText().equals("EXCLUDED")?"EXCLUDED":"UNRESOLVED";
            reason="Region remains inventoried; its "+r.path("admission").asText()+" admission does not establish supported semantic analysis";
        }
        d.setAll(Json.obj("subject_id",subject,"subject_kind",kind,"path",kind.equals("SOURCE_ROOT")?f.input.base():f.input.path(),"inclusion_state",inclusion,"source_set_role",f.role,"origin",f.record.path("origin"),"ownership",f.record.path("ownership"),"component_role","UNKNOWN","reason",reason,"evidence_refs",Json.arr(evidence),"requirement_refs",REQ,"context_id",f.context));if(region!=null)d.put("region_id",region);array("scope_decisions").add(d);return id(d);
    }
    private static List<String> sortedIds(ArrayNode a){List<String> ids=new ArrayList<>();for(JsonNode n:a)ids.add(id(n));return ids.stream().sorted().distinct().toList();}
    private static List<String> distinctSorted(ArrayNode a){List<String> ids=new ArrayList<>();for(JsonNode n:a)ids.add(n.asText());return ids.stream().sorted().distinct().toList();}
    public static String hostBinding(Path project)throws Exception {
        StringBuilder s=new StringBuilder();
        for(String dir:List.of("src/main/java","src/main/resources","target/classes"))try(var walk=Files.walk(project.resolve(dir))){for(Path p:walk.filter(Files::isRegularFile).sorted().toList())s.append(project.relativize(p).toString().replace('\\','/')).append('\0').append(Hashing.sha256HexOfFile(p)).append('\n');}
        for(Class<?> type:List.of(com.fasterxml.jackson.databind.ObjectMapper.class,com.fasterxml.jackson.core.JsonFactory.class,com.fasterxml.jackson.annotation.JsonProperty.class,com.networknt.schema.SchemaRegistry.class)) {
            Path artifact=Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());s.append(type.getName()).append('\0').append(Hashing.sha256HexOfFile(artifact)).append('\n');
        }
        for(String name:List.of("com.ethlo.time.ITU","com.fasterxml.jackson.dataformat.yaml.YAMLFactory","org.yaml.snakeyaml.Yaml","org.slf4j.LoggerFactory")) {
            Class<?> type=Class.forName(name,false,DevelopmentAnalysis.class.getClassLoader());
            Path artifact=Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());s.append(name).append('\0').append(Hashing.sha256HexOfFile(artifact)).append('\n');
        }
        Path javaHome=Path.of(System.getProperty("java.home"));for(String name:List.of("bin/java.exe","bin/server/jvm.dll","lib/modules")){Path p=javaHome.resolve(name);if(Files.isRegularFile(p))s.append("java-runtime/").append(name).append('\0').append(Hashing.sha256HexOfFile(p)).append('\n');}
        s.append("storage-boundary\0").append(Hashing.sha256HexOfFile(project.resolve("tools/package-storage.ps1")));
        s.append("pom\0").append(Hashing.sha256HexOfFile(project.resolve("pom.xml")));return Hashing.sha256Hex(s.toString());
    }
}
