package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResolverContextsTest {
    static JsonNode oldProfile(JsonNode cat,String context){String id="";for(JsonNode c:cat.path("contexts"))if(c.path("id").asText().equals(context))id=c.path("resolver_profile_id").asText();for(JsonNode p:cat.path("resolver_profiles"))if(p.path("id").asText().equals(id))return p;throw new IllegalArgumentException("MISSING_RESOLVER_PROFILE");}
    static boolean oldCommonjs(JsonNode cat,String context){String syntax="";for(JsonNode c:cat.path("contexts"))if(c.path("id").asText().equals(context))syntax=c.path("syntax_profile_id").asText();for(JsonNode s:cat.path("syntax_profiles"))if(s.path("id").asText().equals(syntax))return s.path("parse_goal").asText().equals("COMMONJS");return false;}
    static String oldTarget(JsonNode cat,List<ObjectNode> payloads,String file,String context){if(file==null)return null;String purpose="";for(JsonNode c:cat.path("contexts"))if(c.path("id").asText().equals(context))purpose=c.path("purpose").asText();Set<String> all=new TreeSet<>(),same=new TreeSet<>();for(JsonNode p:payloads)if(p.path("source_file_id").asText().equals(file))for(JsonNode u:p.path("parse_units")){String cid=u.path("context_id").asText();all.add(cid);for(JsonNode c:cat.path("contexts"))if(c.path("id").asText().equals(cid)&&c.path("purpose").asText().equals(purpose))same.add(cid);}Set<String> selected=same.isEmpty()?all:same;return selected.size()==1?file+"|"+selected.iterator().next():null;}
    @Test void indexedSelectionsMatchScanRulesWithReloadAndFreshInvocation()throws Exception {
        for(boolean staged:List.of(false,true)) {
            try(var graph=staged?new GraphSpill(Path.of(""),1,64L<<20):null;var scope=graph==null?null:graph.activate()) {
                ObjectNode cat=Json.obj("contexts",Json.arr(),"syntax_profiles",Json.arr(Json.obj("id","s","parse_goal","COMMONJS"),Json.obj("id","m","parse_goal","MODULE")),"resolver_profiles",Json.arr(Json.obj("id","r","policy","first"),Json.obj("id","r","policy","second")));
                ArrayNode cs=(ArrayNode)cat.path("contexts");
                for(String id:List.of("prod","test","prod2"))cs.add(Json.obj("id",id,"purpose",id.equals("test")?"TEST":"PRODUCTION","syntax_profile_id",id.equals("test")?"m":"s","resolver_profile_id","r"));
                List<ObjectNode> ps=new ArrayList<>();
                ps.add(Json.obj("source_file_id","one","parse_units",Json.arr(Json.obj("context_id","prod"))));
                ps.add(Json.obj("source_file_id","mixed","parse_units",Json.arr(Json.obj("context_id","prod"),Json.obj("context_id","test"))));
                ps.add(Json.obj("source_file_id","ambiguous","parse_units",Json.arr(Json.obj("context_id","prod"),Json.obj("context_id","prod2"))));
                ps.add(Json.obj("source_file_id","duplicate","parse_units",Json.arr(Json.obj("context_id","prod"),Json.obj("context_id","prod"))));
                for(int i=0;i<200;i++)cs.add(Json.obj("id","unused"+i,"purpose","TEST","syntax_profile_id","m","resolver_profile_id","r"));
                String before=Json.canonical(cat);ResolverContexts index=new ResolverContexts(cat,ps);
                for(String context:List.of("prod","test","prod2","missing")) {
                    assertEquals(oldCommonjs(cat,context),index.isCommonjs(context));
                    if(context.equals("missing"))assertEquals("MISSING_RESOLVER_PROFILE",assertThrows(IllegalArgumentException.class,()->index.profile(context)).getMessage());else assertEquals(oldProfile(cat,context),index.profile(context));
                    for(String file:Arrays.asList("one","mixed","ambiguous","duplicate","absent",null))assertEquals(oldTarget(cat,ps,file,context),index.target(file,context));
                }
                assertEquals("mixed|test",index.target("mixed","test"));assertNull(index.target("ambiguous","prod"));assertNull(index.target("mixed","missing"));
                assertEquals(before,Json.canonical(cat));
                ((ObjectNode)cs.get(0)).put("syntax_profile_id","m");
                assertTrue(index.isCommonjs("prod"));assertFalse(new ResolverContexts(cat,ps).isCommonjs("prod"));
                if(graph!=null)assertTrue(graph.loads>0);
            }
        }
    }
}
