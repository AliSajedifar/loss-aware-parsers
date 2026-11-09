package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import org.jsparser.common.Hashing;
import org.jsparser.identity.Keys;

/** Finite, data-only root discovery. The snapshot is the bounded collection, never the upstream repository. */
public final class ProjectInventory {
    public final ObjectNode policy;
    final FrozenCustody frozen;
    final Map<String,SourceView> sourceViews=new TreeMap<>();
    boolean viewMode(){return SourceView.route(policy);}
    public final ArrayNode inventory=Json.arr(), ledger=Json.arr(), measurements=Json.arr();
    public final SortedMap<String,byte[]> bytes=new TreeMap<>();
    public final SortedMap<String,JsonNode> manifests=new TreeMap<>();
    public final Map<String,ObjectNode> units=new TreeMap<>(),roots=new TreeMap<>();
    private final Map<String,JsonNode> selections=new TreeMap<>();
    private final Set<String> bins=new TreeSet<>();
    private ObjectNode frozenScientific;
    private List<EvidenceSpec> recordingEvidence;
    private String lastResolverHash;
    private record EvidenceSpec(String kind,String anchor,String rule,String description) {}
    private static final Set<String> STORES=Set.of("node_modules",".git",".m2",".runtime",".cache",".yarn");
    public ProjectInventory(Path request)throws Exception {
        this((ObjectNode)Json.read(request,ResourceLimits.manifest()),false);
    }
    /** Prepare current full-source membership through exactly the production discovery rules. */
    static ProjectInventory prepare(ObjectNode configuration,Path sourceRoot)throws Exception {
        ObjectNode request=configuration.deepCopy();
        if(!request.path("route").asText().equals("PROJECT_ROOTS_R9") || request.has("frozen_custody") || request.has("source_views") || request.has("prepared_views"))
            throw new IllegalArgumentException("PREPARE_REQUIRES_ORDINARY_PROJECT_ROOTS_R9");
        Json.str(request,"revision");
        if(!request.path("roots").isArray() || request.path("roots").isEmpty())throw new IllegalArgumentException("PREPARE_REQUIRES_ROOTS");
        request.put("input_root",sourceRoot.toRealPath().toString());
        return new ProjectInventory(request,true);
    }
    private ProjectInventory(ObjectNode request,boolean prepare)throws Exception {
        policy=request;
        only(policy,"route","repository_key","revision","input_root","roots","content_manifest_sha256","profiles","exclude","upstream","boundary","memberships","source_provenance","frozen_custody","source_views","prepared_views");
        if(!SourceView.projectRoute(policy))throw new IllegalArgumentException("PROJECT_ROUTE");
        if(!policy.path("repository_key").asText().startsWith("bounded-collection:"))throw new IllegalArgumentException("COLLECTION_ID_REQUIRED");
        Path base=Path.of(Json.str(policy,"input_root")).toRealPath();
        if(viewMode()) {
            long total=0;Set<String> folded=new HashSet<>();Map<String,SourceView> prepared=new TreeMap<>();
            for(JsonNode d:policy.path("prepared_views")){SourceView v=SourceView.restore(d);if(prepared.put(Json.str(d.path("selection"),"path"),v)!=null)throw new IllegalArgumentException("VIEW_DUPLICATE_PREPARED");}
            if(prepared.size()!=policy.path("source_views").size())throw new IllegalArgumentException("VIEW_PREPARATION_REQUIRED");
            for(JsonNode selector:policy.path("source_views")) {
                String path=ProjectInventory.safe(Json.str(selector,"path"));boolean inside=false;
                for(JsonNode r:policy.path("roots"))if(r.asText().equals(".")||path.startsWith(safe(r.asText())+"/"))inside=true;
                if(!inside||!folded.add(path.toLowerCase(Locale.ROOT)))throw new IllegalArgumentException("VIEW_PATH_SCOPE_OR_DUPLICATE");
                SourceView v=prepared.get(path);if(v==null||!v.descriptor.path("selection").equals(selector))throw new IllegalArgumentException("VIEW_PREPARED_SELECTION");if((total+=v.descriptor.path("original_byte_length").asLong())>ResourceLimits.inputCollection())throw new IllegalArgumentException("PROJECT_BYTE_CAP");
                sourceViews.put(path,v);bytes.put(path,v.admitted);
            }
            for(var e:sourceViews.entrySet())inventory.add(Json.obj("path",e.getKey(),"kind","FILE","raw_sha256",e.getValue().descriptor.path("original_sha256")));
            if(!Keys.hash(inventory).equals(Json.str(policy,"content_manifest_sha256")))throw new IllegalArgumentException("PROJECT_SOURCE_BINDING_MISMATCH");
        } else {
        long start=System.nanoTime();SortedMap<String,Path> discovered=new TreeMap<>();Set<String> folded=new HashSet<>();int[] count={0};
        for(JsonNode root:policy.path("roots")) {
            String logical=safe(root.asText());Path dir=base.resolve(logical).normalize();
            if(!dir.startsWith(base)||!Files.isDirectory(dir,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(dir))throw new IllegalArgumentException("ROOT_NOT_REGULAR_DIRECTORY");
            // Resolve each ancestor, including Windows junctions, before walking it.
            if(!dir.toRealPath().startsWith(base))throw new IllegalArgumentException("ROOT_LINK_ESCAPE");
            Files.walkFileTree(dir,EnumSet.noneOf(FileVisitOption.class),ResourceLimits.depth(),new SimpleFileVisitor<>() {
                public FileVisitResult preVisitDirectory(Path p,BasicFileAttributes a)throws java.io.IOException {
                    if(++count[0]>ResourceLimits.entries())throw new java.io.IOException("DISCOVERY_ENTRY_CAP");
                    String name=p.getFileName().toString(),path=logical(base,p);
                    if(a.isSymbolicLink()||a.isOther()||!p.toRealPath().startsWith(base)||STORES.contains(name)) {ledger.add(Json.obj("path",path,"state","TRAVERSAL_EXCLUDED","reason","Link or explicit runtime/storage boundary; no origin inference"));return FileVisitResult.SKIP_SUBTREE;}
                    return FileVisitResult.CONTINUE;
                }
                public FileVisitResult visitFile(Path p,BasicFileAttributes a)throws java.io.IOException {
                    if(++count[0]>ResourceLimits.entries())throw new java.io.IOException("DISCOVERY_ENTRY_CAP");String path=logical(base,p),name=p.getFileName().toString();
                    if(name.equals(".env")||name.startsWith(".env.")||name.endsWith(".zip")||!a.isRegularFile()||a.isSymbolicLink()||a.isOther()||!p.toRealPath().startsWith(base)) {ledger.add(Json.obj("path",path,"state","UNACQUIRED","reason","Sensitive, archive or nonregular input outside byte acquisition policy"));return FileVisitResult.CONTINUE;}
                    if(discovered.containsKey(path))return FileVisitResult.CONTINUE;
                    if(!folded.add(path.toLowerCase(Locale.ROOT)))throw new java.io.IOException("CASE_COLLISION:"+path);
                    if(a.size()>ResourceLimits.inputFile())throw new java.io.IOException("SOURCE_FILE_CAP:"+path);discovered.put(path,p);return FileVisitResult.CONTINUE;
                }
            });
        }
        measurements.add(Json.obj("phase","project_discovery","elapsed_ns",System.nanoTime()-start,"entries",count[0]));start=System.nanoTime();long total=0;
        for(var e:discovered.entrySet()) {byte[] raw=Files.readAllBytes(e.getValue());if(raw.length>ResourceLimits.inputFile()||(total+=raw.length)>ResourceLimits.inputCollection())throw new IllegalArgumentException("PROJECT_BYTE_CAP");bytes.put(e.getKey(),raw);inventory.add(Json.obj("path",e.getKey(),"kind","FILE","raw_sha256",Hashing.sha256Hex(raw)));}
        String contentHash=Keys.hash(inventory);
        if(prepare)policy.put("content_manifest_sha256",contentHash);
        else if(!contentHash.equals(Json.str(policy,"content_manifest_sha256")))throw new IllegalArgumentException("PROJECT_SOURCE_BINDING_MISMATCH:"+contentHash);
        measurements.add(Json.obj("phase","project_acquisition","elapsed_ns",System.nanoTime()-start,"original_bytes",total,"files",bytes.size()));
        }
        frozen=policy.has("frozen_custody")?new FrozenCustody(policy.path("frozen_custody"),Json.str(policy,"revision"),bytes):null;
        for(var e:bytes.entrySet())if(e.getKey().equals("package.json")||e.getKey().endsWith("/package.json")) {
            JsonNode m=Json.MAPPER.readTree(sourceViews.containsKey(e.getKey())&&sourceViews.get(e.getKey()).descriptor.path("mode").asText().equals("JSON_MEMBERS")?sourceViews.get(e.getKey()).metadata.getBytes(java.nio.charset.StandardCharsets.UTF_8):e.getValue());if(!m.isObject())throw new IllegalArgumentException("PACKAGE_MANIFEST_OBJECT");String dir=parent(e.getKey());manifests.put(dir,m);
            JsonNode bin=m.path("bin");if(bin.isTextual())bins.add(join(dir,bin.asText()));else if(bin.isObject())for(JsonNode v:bin)if(v.isTextual())bins.add(join(dir,v.asText()));
            // A literal script consisting solely of a local path is entry evidence, never executed.
            for(JsonNode v:m.path("scripts"))if(v.isTextual()&&v.asText().matches("\\./[A-Za-z0-9_./-]+"))bins.add(join(dir,v.asText()));
        }
        for(JsonNode r:policy.path("roots"))manifests.putIfAbsent(safe(r.asText()),Json.obj());
        // A lexical source reference is admission evidence only, never proof of a loader binding.
        var references=java.util.regex.Pattern.compile("(?:require\\s*\\(\\s*|from\\s+|import\\s*\\(?\\s*)['\"](\\.\\.?/[^'\"\\r\\n]+)['\"]");
        for(var source:bytes.entrySet())if(source.getKey().matches(".*\\.(js|mjs|cjs|jsx)$")) {
            var matcher=references.matcher(new String(source.getValue(),java.nio.charset.StandardCharsets.UTF_8));
            while(matcher.find())try {String target=join(parent(source.getKey()),matcher.group(1));byte[] raw=bytes.get(target);if(raw!=null&&raw.length>=2&&raw[0]=='#'&&raw[1]=='!'){bins.add(target);ledger.add(Json.obj("path",target,"state","SOURCE_REFERENCED_ENTRY_CANDIDATE","referrer",source.getKey(),"reason","Bounded source-literal plus shebang admission evidence; no loader-binding or execution claim"));}}catch(IllegalArgumentException outside){/* An out-of-bound literal is retained later as a semantic lookup. */}
        }
        for(JsonNode profile:policy.path("profiles")) {
            only(profile,"root","goal","jsx","realm","purpose","extensions","directory_index","aliases","adopt_jsconfig","configuration_evidence","literal_configurations");
            String root=safe(Json.str(profile,"root"));if(selections.putIfAbsent(root,profile)!=null)throw new IllegalArgumentException("DUPLICATE_ROOT_PROFILE");
        }
        for(var e:manifests.entrySet()) {
            JsonNode ws=e.getValue().path("workspaces");if(ws.isObject())ws=ws.path("packages");
            for(JsonNode w:ws) {String pattern=join(e.getKey(),w.asText());List<String> present=manifests.keySet().stream().filter(p->glob(pattern,p)).toList();ledger.add(Json.obj("path",pattern,"state",present.isEmpty()?"DECLARED_UNACQUIRED_WORKSPACE":"DECLARED_WORKSPACE","present_roots",present,"reason","Manifest declaration; bounded collection is not a repository census"));}
        }
        for(String path:bytes.keySet())ledger.add(Json.obj("path",path,"unit",unitPath(path),"state",admitted(path)?"ADMITTED_SOURCE":excluded(path)?"POLICY_EXCLUDED_SOURCE":"RESOLUTION_ONLY_OR_ASSET","role",role(path),"origin","UNKNOWN","ownership","UNKNOWN","reason",admitted(path)?"Source extension or positively declared executable entry":"Explicit policy or data-only nonprogram input"));
    }
    /** Private resolver-only snapshot; source bodies are not duplicated. */
    private ProjectInventory(ProjectInventory source) {
        policy=source.policy.deepCopy();frozen=source.frozen;sourceViews.putAll(source.sourceViews);inventory.addAll(source.inventory.deepCopy());
        source.manifests.forEach((path,value)->manifests.put(path,value.deepCopy()));
        Set<String> configuration=new HashSet<>();
        for(JsonNode paths:policy.findValues("literal_configurations"))for(JsonNode path:paths)configuration.add(path.asText());
        for(String base:manifests.keySet()){configuration.add(join(base,"package.json"));configuration.add(join(base,"jsconfig.json"));}
        for(String path:configuration)if(source.bytes.containsKey(path))bytes.put(path,source.bytes.get(path).clone());
        frozenScientific=scientific();
    }
    /** Explicit immutable computation lifetime. Create a new scope after changing inventory/policy/configuration.
     * Ordinary resolver/scientific calls below retain their live mutable-input behavior. */
    ResolverComputations computations(){return new ResolverComputations(this);}
    static final class ResolverComputations {
        private final ProjectInventory live,view;
        private final String scientificText;
        private final Set<String> declaredConfigurations=new HashSet<>();
        private record Selection(String base,String goal,String profile) {}
        private record Template(ObjectNode result,String configurationHash,List<EvidenceSpec> evidence) {}
        private final Map<Selection,Template> templates=new HashMap<>();
        long resolverMisses,evidenceInsertions;
        ResolverComputations(ProjectInventory source){
            live=source;view=new ProjectInventory(source);scientificText=Json.canonical(view.frozenScientific);
            for(JsonNode paths:view.policy.findValues("literal_configurations"))for(JsonNode path:paths)declaredConfigurations.add(path.asText());
        }
        String scientificCanonical(){return scientificText;}
        ObjectNode scientific(){return view.frozenScientific.deepCopy();}
        ObjectNode resolver(String file,JsonNode selection,Keys keys,ArrayNode evidence,Set<String> known)throws Exception {
            // Explicit ad-hoc configurations outside this snapshot keep the ordinary live API path.
            for(JsonNode path:selection.path("literal_configurations"))if(!declaredConfigurations.contains(path.asText())){live.dependencyInventoryHashes.clear();return live.buildResolver(file,selection,keys,evidence,known,null);}
            Selection key=new Selection(view.unitPath(file),view.goal(file,selection),Json.canonical(selection));
            Template template=templates.get(key);
            if(template==null){
                resolverMisses++;view.recordingEvidence=new ArrayList<>();
                try{ObjectNode result=view.buildResolver(file,selection.deepCopy(),new Keys(),Json.arr(),new HashSet<>(),scientificText);template=new Template(result,view.lastResolverHash,List.copyOf(view.recordingEvidence));templates.put(key,template);}
                finally{view.recordingEvidence=null;}
            }
            for(EvidenceSpec e:template.evidence){int before=evidence.size();view.evidence(keys,evidence,known,e.kind,e.anchor,e.rule,e.description);evidenceInsertions+=evidence.size()-before;}
            ObjectNode result=template.result.deepCopy();result.setAll(keys.record("resolver-profile","configuration_sha256",template.configurationHash));return result;
        }
        ObjectNode work(){return Json.obj("scientific_builds",1,"scientific_canonicalizations",1,"policy_anchor_assemblies",resolverMisses,"resolver_misses",resolverMisses,"evidence_insertions",evidenceInsertions,"dependency_hash_builds",view.dependencyInventoryHashes.size());}
    }
    public static String safe(String p) {if(p.isEmpty()||p.startsWith("/")||p.contains("\\")||p.contains(":")||Arrays.asList(p.split("/",-1)).contains(".."))throw new IllegalArgumentException("UNSAFE_LOGICAL_PATH:"+p);return p;}
    static void only(JsonNode n,String... allowed){if(!n.isObject())throw new IllegalArgumentException("POLICY_OBJECT");Set<String> names=Set.of(allowed);for(var field:n.properties())if(!names.contains(field.getKey()))throw new IllegalArgumentException("UNKNOWN_POLICY_FIELD:"+field.getKey());}
    static String logical(Path root,Path p){return root.relativize(p).toString().replace('\\','/');}
    public static String parent(String p){return p.contains("/")?p.substring(0,p.lastIndexOf('/')):".";}
    public static String join(String base,String path){if(path.startsWith("/")||path.contains("\\")||path.contains(":"))throw new IllegalArgumentException("UNSAFE_TARGET");Deque<String> parts=new ArrayDeque<>();for(String part:(base+"/"+path).split("/")){if(part.isEmpty()||part.equals("."))continue;if(part.equals("..")){if(parts.isEmpty())throw new IllegalArgumentException("TARGET_ESCAPE");parts.removeLast();}else parts.addLast(part);}return safe(parts.isEmpty()?".":String.join("/",parts));}
    static boolean glob(String pattern,String path){StringBuilder s=new StringBuilder("^");for(int i=0;i<pattern.length();i++){char c=pattern.charAt(i);if(c=='*'){boolean twice=i+1<pattern.length()&&pattern.charAt(i+1)=='*';s.append(twice?".*":"[^/]*");if(twice)i++;}else s.append(java.util.regex.Pattern.quote(String.valueOf(c)));}return path.matches(s+"$");}
    String unitPath(String file){return manifests.keySet().stream().filter(p->p.equals(".")||file.startsWith(p+"/")).max(Comparator.comparingInt(String::length)).orElseThrow();}
    JsonNode selection(String file){return selections.entrySet().stream().filter(e->e.getKey().equals(".")||file.equals(e.getKey())||file.startsWith(e.getKey()+"/")).max(Comparator.comparingInt(e->e.getKey().length())).map(Map.Entry::getValue).orElse(Json.obj());}
    boolean excluded(String file){for(JsonNode p:policy.path("exclude"))if(glob(p.asText(),file))return true;return false;}
    boolean configuration(String file){if(frozen!=null&&frozen.configuration(file))return true;String name=file.substring(file.lastIndexOf('/')+1);return name.equals("package.json")||name.equals(".eslintrc.js")||name.equals("jsconfig.json")||name.endsWith(".config.js")||name.endsWith(".config.mjs");}
    String provenance(String file,String field){for(JsonNode row:policy.path("source_provenance"))if(glob(row.path("pattern").asText(),file))return row.path(field).asText("UNKNOWN");return "UNKNOWN";}
    boolean admitted(String file){return !excluded(file)&&!configuration(file)&&(file.matches(".*\\.(js|mjs|cjs|jsx|vue|ejs|pug|dust|html)$")||bins.contains(file));}
    String role(String file){return configuration(file)?"CONFIGURATION":selection(file).path("purpose").asText("PRODUCTION");}
    String goal(String file){return goal(file,selection(file));}
    String goal(String file,JsonNode selection){return file.endsWith(".cjs")?"COMMONJS":file.endsWith(".mjs")?"MODULE":selection.path("goal").asText(manifests.get(unitPath(file)).path("type").asText().equals("module")?"MODULE":"COMMONJS");}
    List<JsonNode> profilesFor(String file){List<JsonNode> result=new ArrayList<>();result.add(selection(file));for(JsonNode m:policy.path("memberships")){only(m,"pattern","profile");if(glob(m.path("pattern").asText(),file)){result.add(m.path("profile"));}}
        if(file.matches(".*\\.(ejs|pug|dust|html)$")) {
            List<JsonNode> derived=new ArrayList<>();for(JsonNode p:result){ObjectNode host=((ObjectNode)p).deepCopy();host.put("goal","SCRIPT");host.put("realm","SERVER");derived.add(host);
                if(!file.endsWith(".pug")){ObjectNode browser=host.deepCopy();browser.put("realm","BROWSER");browser.put("container_browser",true);derived.add(browser);}}
            return derived;
        }return result;}
    private final Map<Boolean,String> dependencyInventoryHashes=new HashMap<>();
    void beginAnalysis(){dependencyInventoryHashes.clear();}
    private String dependencyInventoryHash(boolean directoryIndex){return dependencyInventoryHashes.computeIfAbsent(directoryIndex,key->Keys.hash(Json.obj("inventory",inventory,"policy",frozenScientific==null?scientific():frozenScientific,"directory_index",key)));}
    public List<DevelopmentAnalysis.Input> inputs(){return bytes.entrySet().stream().map(e->new DevelopmentAnalysis.Input(e.getKey(),e.getValue(),goal(e.getKey()),selection(e.getKey()).path("jsx").asBoolean(e.getKey().endsWith(".jsx")),unitPath(e.getKey()))).toList();}
    ObjectNode scientific(){ObjectNode p=policy.deepCopy();p.remove("input_root");p.remove("prepared_views");if(viewMode()){ObjectNode views=Json.obj();sourceViews.forEach((path,v)->views.set(path,v.descriptor.path("view_sha256")));p.set("view_bindings",views);}if(p.has("frozen_custody"))((ObjectNode)p.path("frozen_custody")).remove(List.of("manifest_path","raw_root"));return p;}
    String evidence(Keys keys,ArrayNode rows,String kind,String anchor,String rule,String description){ObjectNode e=keys.record("evidence","evidence_kind",kind,"input_anchor",anchor,"rule_or_none",rule,"occurrence_ordinal","0");e.setAll(Json.obj("kind",kind,"description",description,"input_ids",Json.arr(),"diagnostic_ids",Json.arr(),"requirement_refs",DevelopmentAnalysis.REQ,"rule_id",rule));if(!rows.findValuesAsText("id").contains(e.path("id").asText()))rows.add(e);return e.path("id").asText();}
    String evidence(Keys keys,ArrayNode rows,Set<String> known,String kind,String anchor,String rule,String description){if(recordingEvidence!=null)recordingEvidence.add(new EvidenceSpec(kind,anchor,rule,description));ObjectNode e=keys.record("evidence","evidence_kind",kind,"input_anchor",anchor,"rule_or_none",rule,"occurrence_ordinal","0");e.setAll(Json.obj("kind",kind,"description",description,"input_ids",Json.arr(),"diagnostic_ids",Json.arr(),"requirement_refs",DevelopmentAnalysis.REQ,"rule_id",rule));if(known.add(e.path("id").asText()))rows.add(e);return e.path("id").asText();}
    void createUnits(String snapshot,Keys keys,ArrayNode unitRows,ArrayNode rootRows,ArrayNode evidence,ArrayNode decisions) {
        for(var e:manifests.entrySet()) {String path=e.getKey(),kind=e.getValue().has("workspaces")?"WORKSPACE_ROOT":e.getValue().has("name")?"PACKAGE":"SCRIPT_ROOT";
            String ev=evidence(keys,evidence,"CONFIGURATION",path,"PROJECT_INVENTORY_R9","Discovered unit at "+path+"; manifest="+manifestText(path));
            ObjectNode u=keys.record("unit","snapshot",snapshot,"path",path,"unit_kind",kind);u.setAll(Json.obj("repository_snapshot_id",snapshot,"unit_kind",kind,"module_path",path,"context_ids",Json.arr(),"dependency_edges",Json.arr(),"completeness_status","INCOMPLETE","diagnostic_ids",Json.arr(),"evidence_refs",Json.arr(ev),"requirement_refs",DevelopmentAnalysis.REQ));if(e.getValue().has("name"))u.set("declared_package_name",e.getValue().path("name"));units.put(path,u);unitRows.add(u);
            ObjectNode r=keys.record("root","unit",u.path("id").asText(),"path",path);r.setAll(Json.obj("build_unit_id",u.path("id"),"path",path,"source_set_role","PRODUCTION","origin","UNKNOWN","ownership","UNKNOWN","inclusion_state","INCLUDED","requirement_refs",DevelopmentAnalysis.REQ));roots.put(path,r);rootRows.add(r);
            for(ObjectNode x:List.of(u,r)){String type=x==u?"BUILD_UNIT":"SOURCE_ROOT";ObjectNode d=keys.record("scope-decision","subject",x.path("id").asText(),"subject_kind",type,"context_or_none","<none>","region_or_none","<none>","decision_role","PRODUCTION");d.setAll(Json.obj("subject_id",x.path("id"),"subject_kind",type,"path",path,"inclusion_state","INCLUDED","source_set_role","PRODUCTION","origin","UNKNOWN","ownership","UNKNOWN","component_role","UNKNOWN","reason","Discovered package/root retained even without admitted programs","evidence_refs",Json.arr(ev),"requirement_refs",DevelopmentAnalysis.REQ));decisions.add(d);}
        }
    }
    ObjectNode resolver(String file,Keys keys,ArrayNode evidence) throws Exception {
        return resolver(file,selection(file),keys,evidence);
    }
    ObjectNode resolver(String file,JsonNode select,Keys keys,ArrayNode evidence) throws Exception {
        dependencyInventoryHashes.clear();
        return buildResolver(file,select,keys,evidence,new HashSet<>(evidence.findValuesAsText("id")),null);
    }
    private ObjectNode buildResolver(String file,JsonNode select,Keys keys,ArrayNode evidence,Set<String> known,String scientificText) throws Exception {
        String base=unitPath(file);JsonNode manifest=manifests.get(base);ArrayNode aliases=Json.arr();
        String anchor=scientificText==null?Json.canonical(Json.arr(base,select,scientific())):"["+Json.canonical(Json.node(base))+","+Json.canonical(select)+","+scientificText+"]";
        String ev=evidence(keys,evidence,known,"PROFILE_RULE",anchor,"EXPLICIT_PROJECT_PROFILE_R9","Precedence: explicit profile, adopted literal bundler data, CommonJS manifest aliases, explicitly adopted jsconfig. Within each data declaration tier, exact rules precede longest prefixes with lexical tie breaks; explicit profile array order is preserved. First matching rule wins; no configuration execution. Selection="+Json.canonical(select)+"; manifest="+manifestText(base));
        // Explicit profile order takes precedence. Each replacement is a logical inventory path.
        for(JsonNode a:select.path("aliases")) {Json.keys(a,"match_kind","pattern","replacements");ObjectNode rule=(ObjectNode)a.deepCopy();rule.put("ordinal",aliases.size());rule.set("evidence_refs",Json.arr(ev));for(JsonNode p:a.path("replacements"))safe(p.asText());aliases.add(rule);}
        int tierStart=aliases.size();
        boolean dynamicConfiguration=!select.path("configuration_evidence").isEmpty();
        for(JsonNode path:select.path("literal_configurations")) {
            String configPath=safe(path.asText());JsonNode config=bytes.containsKey(configPath)?LiteralConfiguration.read(new String(bytes.get(configPath),java.nio.charset.StandardCharsets.UTF_8)):null;
            String configEv=evidence(keys,evidence,known,"CONFIGURATION",configPath,"LITERAL_BUNDLER_DATA_R9",config==null?"Unsupported or missing configuration; remains unexecuted":"Entire export is literal data; adopted resolve.alias, other fields not executed");
            if(config==null){dynamicConfiguration=true;continue;}
            for(var alias:config.path("resolve").path("alias").properties())if(alias.getValue().isTextual()) {
                String pattern=alias.getKey(),replacement=join(parent(configPath),alias.getValue().asText());boolean exact=pattern.endsWith("$");if(exact)pattern=pattern.substring(0,pattern.length()-1);
                aliases.add(Json.obj("match_kind","EXACT","pattern",pattern,"replacements",Json.arr(replacement),"ordinal",aliases.size(),"evidence_refs",Json.arr(configEv)));
                if(!exact)aliases.add(Json.obj("match_kind","PREFIX","pattern",pattern+"/","replacements",Json.arr(replacement+"/"),"ordinal",aliases.size(),"evidence_refs",Json.arr(configEv)));
            }else dynamicConfiguration=true;
        }
        orderAliasTier(aliases,tierStart);tierStart=aliases.size();
        if(goal(file,select).equals("COMMONJS"))for(var e:manifest.path("_moduleAliases").properties())if(e.getValue().isTextual()) {String dest=join(base,e.getValue().asText());aliases.add(Json.obj("match_kind","EXACT","pattern",e.getKey(),"replacements",Json.arr(dest),"ordinal",aliases.size(),"evidence_refs",Json.arr(ev)));aliases.add(Json.obj("match_kind","PREFIX","pattern",e.getKey()+"/","replacements",Json.arr(dest+"/"),"ordinal",aliases.size(),"evidence_refs",Json.arr(ev)));}
        orderAliasTier(aliases,tierStart);tierStart=aliases.size();
        String jsconfig=join(base,"jsconfig.json");if(select.path("adopt_jsconfig").asBoolean()&&bytes.containsKey(jsconfig)) {JsonNode cfg=Json.MAPPER.readTree(bytes.get(jsconfig)).path("compilerOptions");String cfgBase=join(base,cfg.path("baseUrl").asText("."));for(var e:cfg.path("paths").properties()) {String pattern=e.getKey();boolean prefix=pattern.endsWith("*");if(pattern.substring(0,Math.max(0,pattern.length()-1)).contains("*"))continue;ArrayNode replacements=Json.arr();for(JsonNode v:e.getValue()){String p=v.asText();if(prefix&&!p.endsWith("*"))continue;replacements.add(join(cfgBase,prefix?p.substring(0,p.length()-1):p)+(prefix?"/":""));}if(!replacements.isEmpty())aliases.add(Json.obj("match_kind",prefix?"PREFIX":"EXACT","pattern",prefix?pattern.substring(0,pattern.length()-1):pattern,"replacements",replacements,"ordinal",aliases.size(),"evidence_refs",Json.arr(ev)));}}
        orderAliasTier(aliases,tierStart);
        ArrayNode external=Json.arr();TreeSet<String> names=new TreeSet<>();for(String f:List.of("dependencies","peerDependencies","optionalDependencies"))manifest.path(f).fieldNames().forEachRemaining(names::add);names.forEach(external::add);
        ObjectNode config=Json.obj("mechanism",goal(file,select).equals("COMMONJS")?"COMMONJS":"ESM","lookup_roots",Json.arr(base),"extension_order",select.has("extensions")?select.path("extensions"):goal(file,select).equals("COMMONJS")?Json.arr(".js",".cjs",".json"):Json.arr(),"package_fields",select.path("directory_index").asBoolean(goal(file,select).equals("COMMONJS"))?Json.arr("exports","main","index"):Json.arr("exports","main"),"conditions",Json.arr(goal(file,select).equals("COMMONJS")?"require":"import","default"),"alias_rules",aliases,"external_rules",external,"dynamic_configuration",dynamicConfiguration?"UNEXECUTED_PRESENT":"NONE","dependency_inventory_hash",dependencyInventoryHash(select.path("directory_index").asBoolean(goal(file,select).equals("COMMONJS"))));
        ObjectNode hashConfig=config.deepCopy();for(JsonNode a:hashConfig.path("alias_rules"))((ObjectNode)a).remove("evidence_refs");lastResolverHash=Keys.hash(hashConfig);ObjectNode r=keys.record("resolver-profile","configuration_sha256",lastResolverHash);r.setAll(config);r.setAll(Json.obj("evidence_refs",Json.arr(ev),"requirement_refs",DevelopmentAnalysis.REQ));return r;
    }
    static void orderAliasTier(ArrayNode aliases,int start){List<JsonNode> tier=new ArrayList<>();for(int i=start;i<aliases.size();i++)tier.add(aliases.get(i));tier.sort(Comparator.comparing((JsonNode a)->a.path("match_kind").asText()).thenComparingInt(a->-a.path("pattern").asText().length()).thenComparing(a->a.path("pattern").asText()).thenComparing(a->Json.canonical(a.path("replacements"))));for(int i=0;i<tier.size();i++){((ObjectNode)tier.get(i)).put("ordinal",start+i);aliases.set(start+i,tier.get(i));}}
    private String manifestText(String base){SourceView v=sourceViews.get(join(base,"package.json"));if(v!=null&&v.descriptor.path("mode").asText().equals("JSON_MEMBERS"))return "Selected JSON members (derived punctuation): "+v.metadata;byte[] raw=bytes.get(join(base,"package.json"));return raw==null?"No package manifest; explicit script root":new String(raw,java.nio.charset.StandardCharsets.UTF_8);}
    void dependencies(ObjectNode catalog,ArrayNode diagnostics,Keys keys) {
        ArrayNode evidence=(ArrayNode)catalog.path("evidence");
        for(JsonNode context:catalog.path("contexts")) {
            String base=context.path("configuration_base").asText(),cid=context.path("id").asText();JsonNode manifest=manifests.get(base);ObjectNode unit=units.get(base);
            SortedMap<String,String> dependencies=new TreeMap<>();for(String field:List.of("dependencies","peerDependencies","optionalDependencies"))for(var e:manifest.path(field).properties())dependencies.put(e.getKey(),e.getValue().asText());
            for(var declaration:dependencies.entrySet()) {
                String spec=declaration.getKey(),anchor=join(base,"package.json")+"#"+spec;
                String ev=evidence(keys,evidence,"CONFIGURATION",anchor,"DECLARED_DEPENDENCY_R9","Declared dependency "+spec+"="+declaration.getValue()+"; installed version not established");
                ObjectNode edge=keys.record("dependency","unit",unit.path("id").asText(),"context",cid,"specifier",spec,"declaration_anchor",anchor);
                List<ObjectNode> targets=units.values().stream().filter(u->u.path("declared_package_name").asText().equals(spec)).toList();ObjectNode resolution;
                if(targets.size()==1)resolution=Json.obj("requested",true,"attempted",true,"status","RESOLVED_LOCAL","target",Json.obj("reference_kind","LOCAL","stable_id",targets.getFirst().path("id"),"descriptor","Internal package declaration; no installed-version claim"),"candidates",Json.arr(),"candidate_completeness","COMPLETE","diagnostic_ids",Json.arr(),"evidence_refs",Json.arr(ev));
                else if(targets.isEmpty()) {
                    ObjectNode external=keys.record("external","context",cid,"origin","DECLARED_DEPENDENCY_NO_INSTALLED_CUSTODY","symbol_kind","MODULE","descriptor",spec);external.setAll(Json.obj("context_id",cid,"origin","DECLARED_DEPENDENCY_NO_INSTALLED_CUSTODY","symbol_kind","MODULE","descriptor",spec,"evidence_refs",Json.arr(ev),"requirement_refs",DevelopmentAnalysis.REQ));((ArrayNode)catalog.path("external_symbols")).add(external);
                    resolution=Json.obj("requested",true,"attempted",true,"status","RESOLVED_EXTERNAL","target",Json.obj("reference_kind","EXTERNAL","external_id",external.path("id"),"descriptor",spec),"candidates",Json.arr(),"candidate_completeness","COMPLETE","diagnostic_ids",Json.arr(),"evidence_refs",Json.arr(ev));
                } else {
                    ObjectNode parameters=Json.obj("reason","Multiple discovered roots have this package label");String d=keys.id("diagnostic","code","JS-PACKAGE-LABEL-AMBIGUOUS","category","RESOLUTION","stage","RESOLUTION","context_or_none",cid,"region_or_none","<none>","source_anchor",anchor,"parameters",Json.canonical(parameters),"related_facts",Json.canonical(Json.arr(edge.path("id"))));diagnostics.add(Json.obj("diagnostic_id",d,"code","JS-PACKAGE-LABEL-AMBIGUOUS","category","RESOLUTION","severity","WARNING","stage","RESOLUTION","context_id",cid,"parameters",parameters,"related_fact_ids",Json.arr(edge.path("id")),"disposition","CONTINUED","requirement_refs",DevelopmentAnalysis.REQ,"evidence_refs",Json.arr(ev)));
                    ArrayNode candidates=Json.arr();for(JsonNode u:targets)candidates.add(Json.obj("reference_kind","LOCAL","stable_id",u.path("id")));resolution=Json.obj("requested",true,"attempted",true,"status","AMBIGUOUS","cause_code","DUPLICATE_PACKAGE_LABEL","candidates",candidates,"candidate_completeness","COMPLETE","diagnostic_ids",Json.arr(d),"evidence_refs",Json.arr(ev));
                }
                edge.setAll(Json.obj("source_unit_id",unit.path("id"),"context_id",cid,"specifier",spec,"resolution",resolution,"evidence_refs",Json.arr(ev),"requirement_refs",DevelopmentAnalysis.REQ));((ArrayNode)catalog.path("dependency_edges")).add(edge);((ArrayNode)unit.path("dependency_edges")).add(edge.path("id"));
            }
        }
    }
    void contextDiagnostics(ObjectNode context,JsonNode profile,ArrayNode diagnostics,Keys keys) {
        Map<String,JsonNode> declarations=new HashMap<>();boolean conflict=false;
        for(JsonNode a:profile.path("alias_rules")){String match=a.path("match_kind").asText()+":"+a.path("pattern").asText();JsonNode previous=declarations.putIfAbsent(match,a.path("replacements"));if(previous!=null&&!previous.equals(a.path("replacements")))conflict=true;}
        if(!conflict&&profile.path("dynamic_configuration").asText().equals("NONE"))return;
        String cid=context.path("id").asText(),reason=conflict?"Conflicting alias declarations retained; ordered explicit profile selects first match":"Configuration contains unexecuted portions; explicit static profile does not evaluate or prove runtime configuration";
        if(conflict)context.put("configuration_status","CONFLICTING_DECLARATIONS");
        ObjectNode parameters=Json.obj("reason",reason);String id=keys.id("diagnostic","code","JS-PROJECT-CONFIGURATION-LIMIT","category","RESOLUTION","stage","RESOLUTION","context_or_none",cid,"region_or_none","<none>","source_anchor",context.path("configuration_base").asText(),"parameters",Json.canonical(parameters),"related_facts",Json.canonical(Json.arr(profile.path("id"))));
        diagnostics.add(Json.obj("diagnostic_id",id,"code","JS-PROJECT-CONFIGURATION-LIMIT","category","RESOLUTION","severity","WARNING","stage","RESOLUTION","context_id",cid,"parameters",parameters,"related_fact_ids",Json.arr(profile.path("id")),"disposition","CONTINUED","requirement_refs",DevelopmentAnalysis.REQ,"evidence_refs",profile.path("evidence_refs")));((ArrayNode)context.path("diagnostic_ids")).add(id);
    }
}
