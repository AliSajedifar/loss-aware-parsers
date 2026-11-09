package org.jsparser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.jsparser.identity.Keys;
import static org.jsparser.ProjectInventory.*;
/** Test-only pre-F04 resolver body, pinned to before-fingerprints.json; no production cache calls. */
final class LegacyResolverReference {
    static final class Work {
        long resolverBuilds,scientificBuilds,policyCanonicalizations,evidenceRowsScanned,evidenceInsertions;
        final Map<Boolean,String> dependencyHashes=new HashMap<>();
        ObjectNode report(){return Json.obj("resolver_builds",resolverBuilds,"scientific_builds",scientificBuilds,"full_policy_anchor_canonicalizations",policyCanonicalizations,"dependency_hash_builds",dependencyHashes.size(),"evidence_rows_scanned",evidenceRowsScanned,"evidence_insertions",evidenceInsertions);}
    }
    static ObjectNode scientific(ProjectInventory source,Work work){work.scientificBuilds++;return source.scientific();}
    static String evidence(ProjectInventory source,Work work,Keys keys,ArrayNode rows,String kind,String anchor,String rule,String description){int before=rows.size();work.evidenceRowsScanned+=before;String id=source.evidence(keys,rows,kind,anchor,rule,description);work.evidenceInsertions+=rows.size()-before;return id;}
    static String manifestText(ProjectInventory s,String base){byte[] raw=s.bytes.get(join(base,"package.json"));return raw==null?"No package manifest; explicit script root":new String(raw,java.nio.charset.StandardCharsets.UTF_8);}
    static String dependencyInventoryHash(ProjectInventory s,boolean index,Work work){return work.dependencyHashes.computeIfAbsent(index,key->Keys.hash(Json.obj("inventory",s.inventory,"policy",scientific(s,work),"directory_index",key)));}
    static ObjectNode resolver(ProjectInventory source,String file,JsonNode select,Keys keys,ArrayNode evidence) throws Exception {
        return resolver(source,file,select,keys,evidence,new Work());
    }
    static ObjectNode resolver(ProjectInventory source,String file,JsonNode select,Keys keys,ArrayNode evidence,Work work) throws Exception {
        work.resolverBuilds++;work.policyCanonicalizations++;
        String base=source.unitPath(file);JsonNode manifest=source.manifests.get(base);ArrayNode aliases=Json.arr();
        String ev=evidence(source,work,keys,evidence,"PROFILE_RULE",Json.canonical(Json.arr(base,select,scientific(source,work))),"EXPLICIT_PROJECT_PROFILE_R9","Precedence: explicit profile, adopted literal bundler data, CommonJS manifest aliases, explicitly adopted jsconfig. Within each data declaration tier, exact rules precede longest prefixes with lexical tie breaks; explicit profile array order is preserved. First matching rule wins; no configuration execution. Selection="+Json.canonical(select)+"; manifest="+manifestText(source,base));
        // Explicit profile order takes precedence. Each replacement is a logical inventory path.
        for(JsonNode a:select.path("aliases")) {Json.keys(a,"match_kind","pattern","replacements");ObjectNode rule=(ObjectNode)a.deepCopy();rule.put("ordinal",aliases.size());rule.set("evidence_refs",Json.arr(ev));for(JsonNode p:a.path("replacements"))safe(p.asText());aliases.add(rule);}
        int tierStart=aliases.size();
        boolean dynamicConfiguration=!select.path("configuration_evidence").isEmpty();
        for(JsonNode path:select.path("literal_configurations")) {
            String configPath=safe(path.asText());JsonNode config=source.bytes.containsKey(configPath)?LiteralConfiguration.read(new String(source.bytes.get(configPath),java.nio.charset.StandardCharsets.UTF_8)):null;
            String configEv=evidence(source,work,keys,evidence,"CONFIGURATION",configPath,"LITERAL_BUNDLER_DATA_R9",config==null?"Unsupported or missing configuration; remains unexecuted":"Entire export is literal data; adopted resolve.alias, other fields not executed");
            if(config==null){dynamicConfiguration=true;continue;}
            for(var alias:config.path("resolve").path("alias").properties())if(alias.getValue().isTextual()) {
                String pattern=alias.getKey(),replacement=join(parent(configPath),alias.getValue().asText());boolean exact=pattern.endsWith("$");if(exact)pattern=pattern.substring(0,pattern.length()-1);
                aliases.add(Json.obj("match_kind","EXACT","pattern",pattern,"replacements",Json.arr(replacement),"ordinal",aliases.size(),"evidence_refs",Json.arr(configEv)));
                if(!exact)aliases.add(Json.obj("match_kind","PREFIX","pattern",pattern+"/","replacements",Json.arr(replacement+"/"),"ordinal",aliases.size(),"evidence_refs",Json.arr(configEv)));
            }else dynamicConfiguration=true;
        }
        orderAliasTier(aliases,tierStart);tierStart=aliases.size();
        if(source.goal(file,select).equals("COMMONJS"))for(var e:manifest.path("_moduleAliases").properties())if(e.getValue().isTextual()) {String dest=join(base,e.getValue().asText());aliases.add(Json.obj("match_kind","EXACT","pattern",e.getKey(),"replacements",Json.arr(dest),"ordinal",aliases.size(),"evidence_refs",Json.arr(ev)));aliases.add(Json.obj("match_kind","PREFIX","pattern",e.getKey()+"/","replacements",Json.arr(dest+"/"),"ordinal",aliases.size(),"evidence_refs",Json.arr(ev)));}
        orderAliasTier(aliases,tierStart);tierStart=aliases.size();
        String jsconfig=join(base,"jsconfig.json");if(select.path("adopt_jsconfig").asBoolean()&&source.bytes.containsKey(jsconfig)) {JsonNode cfg=Json.MAPPER.readTree(source.bytes.get(jsconfig)).path("compilerOptions");String cfgBase=join(base,cfg.path("baseUrl").asText("."));for(var e:cfg.path("paths").properties()) {String pattern=e.getKey();boolean prefix=pattern.endsWith("*");if(pattern.substring(0,Math.max(0,pattern.length()-1)).contains("*"))continue;ArrayNode replacements=Json.arr();for(JsonNode v:e.getValue()){String p=v.asText();if(prefix&&!p.endsWith("*"))continue;replacements.add(join(cfgBase,prefix?p.substring(0,p.length()-1):p)+(prefix?"/":""));}if(!replacements.isEmpty())aliases.add(Json.obj("match_kind",prefix?"PREFIX":"EXACT","pattern",prefix?pattern.substring(0,pattern.length()-1):pattern,"replacements",replacements,"ordinal",aliases.size(),"evidence_refs",Json.arr(ev)));}}
        orderAliasTier(aliases,tierStart);
        ArrayNode external=Json.arr();TreeSet<String> names=new TreeSet<>();for(String f:List.of("dependencies","peerDependencies","optionalDependencies"))manifest.path(f).fieldNames().forEachRemaining(names::add);names.forEach(external::add);
        ObjectNode config=Json.obj("mechanism",source.goal(file,select).equals("COMMONJS")?"COMMONJS":"ESM","lookup_roots",Json.arr(base),"extension_order",select.has("extensions")?select.path("extensions"):source.goal(file,select).equals("COMMONJS")?Json.arr(".js",".cjs",".json"):Json.arr(),"package_fields",select.path("directory_index").asBoolean(source.goal(file,select).equals("COMMONJS"))?Json.arr("exports","main","index"):Json.arr("exports","main"),"conditions",Json.arr(source.goal(file,select).equals("COMMONJS")?"require":"import","default"),"alias_rules",aliases,"external_rules",external,"dynamic_configuration",dynamicConfiguration?"UNEXECUTED_PRESENT":"NONE","dependency_inventory_hash",dependencyInventoryHash(source,select.path("directory_index").asBoolean(source.goal(file,select).equals("COMMONJS")),work));
        ObjectNode hashConfig=config.deepCopy();for(JsonNode a:hashConfig.path("alias_rules"))((ObjectNode)a).remove("evidence_refs");ObjectNode r=keys.record("resolver-profile","configuration_sha256",Keys.hash(hashConfig));r.setAll(config);r.setAll(Json.obj("evidence_refs",Json.arr(ev),"requirement_refs",DevelopmentAnalysis.REQ));return r;
    }
}
