package org.jsparser;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.jsparser.source.*;
import org.jsparser.common.Hashing;
import org.jsparser.identity.*;
import java.nio.charset.StandardCharsets;
import java.util.Map;

class CoreTest {
    @Test void strictJsonAndCanonicalDomain() {
        assertThrows(Exception.class,()->Json.parse("{\"x\":1,\"x\":2}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(Exception.class,()->Json.parse("{\"x\":1} {}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(Exception.class,()->Json.bytes(Json.obj("n",1.5)));
        assertThrows(Exception.class,()->Json.bytes(Json.obj("s","\ud800")));
        assertEquals("{\"a\":2,\"z\":1}",Json.canonical(Json.obj("z",1,"a",2)));
    }
    @Test void nativeIdentityAndFinalizedConflicts() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",Hashing.sha256Hex("abc"));
        var key = new SemanticKey("javascript-id-v1-rc1",IdentityKind.SOURCE_FILE,Map.of("path","🙂","snapshot","s"));
        assertEquals("javascript-id-v1-rc1|kind=4:file|path=4:🙂|snapshot=1:s",key.canonicalString());
        var ids=new IdentityService(); var first=ids.idFor(key);
        assertEquals(first,ids.register(key,"final"));
        assertThrows(IdentityConflictException.class,()->ids.register(key,"different"));
        assertThrows(IllegalArgumentException.class,()->new SemanticKey("javascript-id-v1-rc1",IdentityKind.SOURCE_FILE,Map.of("path","\ud800")));
    }
    @Test void originalCoordinatesAndScalarBoundaries() {
        var source=SourceDocument.decode("file", "\ufeff🙂\r\nx\u2028y\u2029z".getBytes(StandardCharsets.UTF_8),"UTF-8");
        var map=source.coordinates();
        assertEquals(7,map.originalOffsetFromUtf16(2));
        assertEquals(new SourcePosition(1,2),map.positionFromUtf16(3));
        assertEquals(new SourcePosition(2,0),map.positionFromUtf16(4));
        assertEquals(new SourcePosition(3,0),map.positionFromUtf16(6));
        assertEquals(new SourcePosition(4,0),map.positionFromUtf16(8));
        assertThrows(IllegalArgumentException.class,()->map.originalOffsetFromUtf16(1));
        assertThrows(IllegalArgumentException.class,()->map.spanFromUtf16("file",4,2));
        assertThrows(SourceDecodingException.class,()->SourceDocument.decode("file",new byte[]{(byte)0xff},"UTF-8"));
        assertThrows(SourceDecodingException.class,()->SourceDocument.decode("file",new byte[0],"UTF-16"));
    }
}
