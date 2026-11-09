package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;

/** Ordered inventory lookup, with a trace of every negative probe inside the bounded universe. */
final class ProjectLookup {
    record Result(String path,String external,String cause,ArrayNode trace) {}
    private final ProjectInventory inventory;
    ProjectLookup(ProjectInventory inventory){this.inventory=inventory;}
    Result lookup(String importer,String spec,JsonNode profile) {
        ArrayNode trace=Json.arr();String base=inventory.unitPath(importer);
        if(spec.isEmpty())return new Result(null,null,"DYNAMIC_SPECIFIER_NOT_ENUMERATED",trace);
        try {
            for(JsonNode alias:profile.path("alias_rules")) {
                String pattern=alias.path("pattern").asText();boolean exact=alias.path("match_kind").asText().equals("EXACT");
                if(exact?spec.equals(pattern):spec.startsWith(pattern)) {
                    trace.add(Json.obj("rule","ALIAS","ordinal",alias.path("ordinal"),"pattern",pattern));
                    for(JsonNode replacement:alias.path("replacements")){String path=probe(replacement.asText()+(exact?"":spec.substring(pattern.length())),profile,trace,0,NativeFinalization.strings(profile.path("package_fields")).contains("index"));if(path!=null)return new Result(path,null,"ALIAS",trace);}
                    return new Result(null,null,"ALIAS_TARGET_OUTSIDE_BOUNDED_INVENTORY",trace);
                }
            }
            if(spec.startsWith(".")){String path=probe(ProjectInventory.join(ProjectInventory.parent(importer),spec)+(spec.endsWith("/")?"/":""),profile,trace,0,NativeFinalization.strings(profile.path("package_fields")).contains("index"));return new Result(path,null,path==null?"MISSING_IN_BOUNDED_INVENTORY":"RELATIVE",trace);}
            if(spec.startsWith("#")) {JsonNode target=inventory.manifests.get(base).path("imports").path(spec);return mapped(base,target,profile,trace,"IMPORTS_RESTRICTION");}
            String name=spec.startsWith("@")?String.join("/",Arrays.copyOf(spec.split("/"),Math.min(2,spec.split("/").length))):spec.split("/")[0];String sub=spec.equals(name)?".":"."+spec.substring(name.length());
            List<String> packages=inventory.manifests.entrySet().stream().filter(e->e.getValue().path("name").asText().equals(name)).map(Map.Entry::getKey).toList();
            if(packages.size()>1)return new Result(null,null,"DUPLICATE_PACKAGE_LABEL_AMBIGUITY",trace);
            if(packages.size()==1) {
                String root=packages.getFirst();JsonNode manifest=inventory.manifests.get(root);trace.add(Json.obj("rule","INTERNAL_PACKAGE","root",root,"subpath",sub));
                if(manifest.has("exports")) {JsonNode exports=manifest.path("exports");JsonNode target=exports.isTextual()||exports.isObject()&&exports.properties().stream().noneMatch(e->e.getKey().startsWith("."))?sub.equals(".")?exports:Json.obj():exports.path(sub);return mapped(root,target,profile,trace,"EXPORTS_RESTRICTION");}
                String target=sub.equals(".")?ProjectInventory.join(root,manifest.path("main").asText("index.js")):ProjectInventory.join(root,sub);String path=probe(target,profile,trace,0,true);return new Result(path,null,path==null?"PACKAGE_ENTRY_OUTSIDE_BOUNDED_INVENTORY":"PACKAGE_MAIN",trace);
            }
            for(JsonNode declared:profile.path("external_rules"))if(declared.asText().equals(name))return new Result(null,spec,"DECLARED_DEPENDENCY_NO_INSTALLED_CUSTODY",trace);
            return new Result(null,null,"UNKNOWN_BARE_SPECIFIER",trace);
        }catch(IllegalArgumentException e){return new Result(null,null,"UNSAFE_OR_UNSUPPORTED_TARGET",trace);}
    }
    private Result mapped(String root,JsonNode value,JsonNode profile,ArrayNode trace,String reason) {
        if(value.isObject()) {
            // Only exact subpaths and a finite condition map are supported; unknown keys block qualification.
            for(var e:value.properties())if(!Set.of("import","require","default").contains(e.getKey()))return new Result(null,null,"UNSUPPORTED_PACKAGE_CONDITION",trace);
            for(var e:value.properties())if(NativeFinalization.strings(profile.path("conditions")).contains(e.getKey())){trace.add(Json.obj("condition",e.getKey()));return mapped(root,e.getValue(),profile,trace,reason);}
        }
        if(!value.isTextual()||!value.asText().startsWith("./")||value.asText().contains("*"))return new Result(null,null,reason,trace);
        String literal=value.asText();
        // A package map establishes one exact package-relative URL, not a legacy probe base.
        // Encoded/separator forms outside this finite subset remain unestablished.
        if(literal.indexOf('\\')>=0||literal.indexOf('%')>=0||literal.indexOf('?')>=0||literal.indexOf('#')>=0||Arrays.stream(literal.substring(2).split("/",-1)).anyMatch(s->s.isEmpty()||s.equals(".")||s.equals("..")||s.equalsIgnoreCase("node_modules"))) {
            trace.add(Json.obj("rule","INVALID_OR_UNSUPPORTED_PACKAGE_TARGET","root",root,"target",literal));
            return new Result(null,null,"INVALID_OR_UNSUPPORTED_PACKAGE_TARGET",trace);
        }
        String target=ProjectInventory.join(root,literal);boolean present=inventory.bytes.containsKey(target);
        trace.add(Json.obj("rule","EXACT_PACKAGE_TARGET","root",root,"path",target,"present",present,"boundary",inventory.policy.path("content_manifest_sha256")));
        return new Result(present?target:null,null,present?reason+"_EXACT":"MAPPED_TARGET_OUTSIDE_BOUNDED_INVENTORY",trace);
    }
    private String probe(String path,JsonNode profile,ArrayNode trace,int depth,boolean index) {
        path=ProjectInventory.safe(path);if(depth>8)return null;
        // An authored directory suffix must not probe a neighboring file or introduce //index.
        boolean directory=path.endsWith("/");while(path.endsWith("/"))path=path.substring(0,path.length()-1);
        if(!directory) {
        trace.add(Json.obj("path",path,"present",inventory.bytes.containsKey(path),"boundary",inventory.policy.path("content_manifest_sha256")));if(inventory.bytes.containsKey(path))return path;
        for(JsonNode ext:profile.path("extension_order")){String candidate=path+ext.asText();trace.add(Json.obj("path",candidate,"present",inventory.bytes.containsKey(candidate)));if(inventory.bytes.containsKey(candidate))return candidate;}
        } else trace.add(Json.obj("rule","EXPLICIT_DIRECTORY","path",path,"directory_index",index));
        if(index) {
            JsonNode manifest=inventory.manifests.get(path);if(manifest!=null&&manifest.has("exports")){trace.add(Json.obj("rule","DIRECTORY_EXPORTS_NOT_BYPASSED"));return null;}
            if(manifest!=null&&manifest.path("main").isTextual()){String result=probe(ProjectInventory.join(path,manifest.path("main").asText()),profile,trace,depth+1,false);if(result!=null)return result;}
            for(JsonNode ext:profile.path("extension_order")){String candidate=path+"/index"+ext.asText();trace.add(Json.obj("path",candidate,"present",inventory.bytes.containsKey(candidate)));if(inventory.bytes.containsKey(candidate))return candidate;}
        }
        return null;
    }
}
