package org.jsparser;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.jsparser.common.Hashing;
import org.jsparser.source.SourceDocument;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;

class ContainerTest {
    @Test void duplicateVueBlocksRemainVisibleAndOffsetCorruptionFails()throws Exception {
        Path root=TestSupport.root();String file="file:"+Hashing.sha256Hex("duplicate-vue"),context="context:"+Hashing.sha256Hex("context");
        String text="<template><span>🙂</span></template>\r\n<script>const one=1;</script>\r\n<script>const two=2;</script><style>x{}</style>";
        var source=SourceDocument.decode(file,text.getBytes(java.nio.charset.StandardCharsets.UTF_8),"UTF-8");var worker=new WorkerSession(root,TestSupport.node());
        var result=worker.run("EXTRACT","SEMANTIC",List.of(new WorkerSession.Input("duplicate",file,context,file,file,text,"MODULE",false)));
        long scripts=result.lines().stream().filter(n->n.path("channel").asText().equals("BLOCK_OBSERVATION_BATCH")&&n.path("record").path("block_kind").asText().equals("SCRIPT")).count();assertEquals(2,scripts);assertEquals("PARTIAL",result.completion().path("units").get(0).path("semantic_outcome").asText());
        var defs=Json.read(root.resolve("src/main/resources/contracts/rc1/javascript-bundle-0.1.0-rc1.schema.json"),1048576).path("$defs");
        var decoder=new ProjectionDecoder(source,context,file,file,0,text.length(),new org.jsparser.identity.Keys(),defs,Set.of(file,context),result.lines());decoder.decode();
        var map=decoder.values.entrySet().stream().filter(e->decoder.kinds.get(e.getKey()).equals("MAP_PROPOSAL")).findFirst().orElseThrow().getValue();DevelopmentAnalysis.verifyMap(map,source);
        ObjectNode corrupted=map.deepCopy();((ObjectNode)corrupted.path("segments").get(0).path("source_span")).put("start_original_byte",1);assertThrows(Exception.class,()->DevelopmentAnalysis.verifyMap(corrupted,source));
        Files.write(root.resolve("target/test-output/container-controls.json"),Json.bytes(Json.obj("ordinary_script_blocks",scripts,"duplicate_disposition","PARTIAL","all_top_level_blocks",decoder.blocks.size(),"offset_corruption","REJECTED")));
    }
}
