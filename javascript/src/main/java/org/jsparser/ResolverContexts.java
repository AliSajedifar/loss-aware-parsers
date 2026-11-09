package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** One resolution invocation's immutable context selections, never a cached verdict. */
final class ResolverContexts {
    private final Map<String,String> syntax=new HashMap<>(),resolver=new HashMap<>(),purpose=new HashMap<>();
    private final Map<String,Boolean> commonjs=new HashMap<>();
    private final Map<String,JsonNode> profiles=new HashMap<>();
    private final Map<String,Set<String>> purposes=new HashMap<>(),fileContexts=new HashMap<>();
    ResolverContexts(JsonNode catalog,List<? extends JsonNode> payloads) {
        try(var work=WorkProgress.begin("resolver_context_index",-1)) {
            for(JsonNode c:WorkProgress.completedRows(catalog.path("contexts"))) {
                String id=c.path("id").asText(),p=c.path("purpose").asText();
                // Preserve the former last-context / first-profile lookup rules.
                syntax.put(id,c.path("syntax_profile_id").asText());resolver.put(id,c.path("resolver_profile_id").asText());purpose.put(id,p);
                purposes.computeIfAbsent(id,k->new HashSet<>()).add(p);
            }
            for(JsonNode s:WorkProgress.completedRows(catalog.path("syntax_profiles")))commonjs.putIfAbsent(s.path("id").asText(),s.path("parse_goal").asText().equals("COMMONJS"));
            for(JsonNode p:WorkProgress.completedRows(catalog.path("resolver_profiles")))profiles.putIfAbsent(p.path("id").asText(),p);
            for(JsonNode p:WorkProgress.completedRows(payloads))for(JsonNode u:WorkProgress.completedRows(p.path("parse_units")))fileContexts.computeIfAbsent(p.path("source_file_id").asText(),k->new TreeSet<>()).add(u.path("context_id").asText());
            work.complete();
        }
    }
    boolean isCommonjs(String context){return commonjs.getOrDefault(syntax.getOrDefault(context,""),false);}
    JsonNode profile(String context){JsonNode p=profiles.get(resolver.getOrDefault(context,""));if(p==null)throw new IllegalArgumentException("MISSING_RESOLVER_PROFILE");return p;}
    String target(String file,String context) {
        if(file==null)return null;
        Set<String> all=fileContexts.getOrDefault(file,Set.of()),same=new TreeSet<>();String wanted=purpose.getOrDefault(context,"");
        for(String id:all)if(purposes.getOrDefault(id,Set.of()).contains(wanted))same.add(id);
        Set<String> selected=same.isEmpty()?all:same;
        return selected.size()==1?file+"|"+selected.iterator().next():null;
    }
}
