package org.jsparser;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.jsparser.common.Hashing;
import org.jsparser.identity.Keys;
import org.jsparser.source.SourceDocument;

class ProjectionTest {
    @Test void realFourFileProjectionClosesIndependentOwners() throws Exception {
        Path root=TestSupport.root();Keys keys=new Keys();
        var session=new WorkerSession(root,TestSupport.node());
        JsonNode defs=Json.read(root.resolve("src/main/resources/contracts/rc1/javascript-bundle-0.1.0-rc1.schema.json"),1048576).path("$defs");
        Map<String,String> dimensions=new HashMap<>();for(JsonNode f:Json.read(root.resolve("src/main/resources/contracts/rc1/FAMILY_REGISTRY_RC1_EN.json"),1048576).path("family_rules"))dimensions.put(f.path("family").asText(),f.path("dimension").asText());
        List<WorkerSession.Input> inputs=new ArrayList<>();Map<String,SourceDocument> docs=new HashMap<>();
        for(String name:List.of("lib.js","main.js","legacy.cjs","Widget.vue")) {
            String file="file:"+Hashing.sha256Hex(name),ctx="context:"+Hashing.sha256Hex(name.endsWith("cjs")?"server":"browser"),region="region:"+Hashing.sha256Hex(name),pu="parse-unit:"+Hashing.sha256Hex(name);
            var doc=SourceDocument.decode(file,Files.readAllBytes(root.resolve("src/test/resources/oracle").resolve(name)),"UTF-8");docs.put(name,doc);
            int start=name.endsWith("vue")?doc.text().indexOf("<script>")+8:0,end=name.endsWith("vue")?doc.text().indexOf("</script>"):doc.text().length();
            inputs.add(new WorkerSession.Input(name,file,ctx,region,pu,doc.text().substring(start,end),name.endsWith("cjs")?"COMMONJS":"MODULE",false,doc.originalBytes(),start));
        }
        var result=session.run("ANALYZE_UNIT","SEMANTIC",inputs);ArrayNode summaries=Json.arr();
        for(var input:inputs) {
            var doc=docs.get(input.key());int offset=input.key().endsWith("vue")?doc.text().indexOf("<script>")+8:0;Set<String> allowed=Set.of(input.fileId(),input.contextId(),input.regionId(),input.parseUnitId());
            var p=new ProjectionDecoder(doc,input.contextId(),input.regionId(),input.parseUnitId(),offset,input.text().length(),keys,defs,allowed,result.lines().stream().filter(l->l.path("unit_key").asText().equals(input.key())).toList());p.decode();
            var closed=CandidateClosure.close(p,keys,dimensions);assertEquals(0,closed.explicitlyDropped());assertFalse(closed.candidates().isEmpty());
            summaries.add(Json.obj("file",input.key(),"facts",p.values.size(),"independent_candidates",closed.candidates().size(),"status","KEYED_CLOSURE_PASS"));
        }
        Files.write(root.resolve("target/test-output/four-file-projection.json"),Json.bytes(summaries));
    }
}
