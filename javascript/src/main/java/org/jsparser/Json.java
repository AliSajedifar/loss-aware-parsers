package org.jsparser;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.jsparser.output.CanonicalJsonWriter;

public final class Json {
    public static final ObjectMapper MAPPER = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    public static final CanonicalJsonWriter WRITER = new CanonicalJsonWriter();
    private Json() {}
    public static ObjectNode obj(Object... kv) {
        ObjectNode out = MAPPER.createObjectNode();
        for (int i=0;i<kv.length;i+=2) out.set((String)kv[i], node(kv[i+1]));
        return out;
    }
    public static ArrayNode arr(Object... values) {
        ArrayNode out = MAPPER.createArrayNode();
        for (Object v: values) out.add(node(v));
        return out;
    }
    public static JsonNode node(Object value) { return value instanceof JsonNode n?n:MAPPER.valueToTree(value); }
    public static String str(JsonNode n, String key) {
        JsonNode v=n.get(key);
        if (v==null || !v.isTextual()) throw new IllegalArgumentException("Missing string: "+key);
        return v.textValue();
    }
    public static long integer(JsonNode n, String key, long max) {
        JsonNode v=n.get(key);
        if (v==null || !v.isIntegralNumber() || !v.canConvertToLong() || v.longValue()<0 || v.longValue()>max)
            throw new IllegalArgumentException("Invalid bounded integer: "+key);
        return v.longValue();
    }
    public static void keys(JsonNode n, String... names) {
        if (!n.isObject()) throw new IllegalArgumentException("Expected object");
        Set<String> actual=new HashSet<>(); n.fieldNames().forEachRemaining(actual::add);
        if (!actual.equals(Set.of(names))) throw new IllegalArgumentException("Wrong fields: "+actual+" expected "+Arrays.toString(names));
    }
    public static byte[] bytes(JsonNode n) { return WRITER.write(n); }
    public static String canonical(JsonNode n) { return new String(bytes(n), StandardCharsets.UTF_8); }
    public static JsonNode parse(byte[] b) throws IOException {
        // Decode first so Jackson cannot silently accept non-UTF-8 encodings or malformed bytes.
        if (b.length>=3 && (b[0]&255)==0xef && (b[1]&255)==0xbb && (b[2]&255)==0xbf)
            throw new IOException("JSON BOM is not permitted");
        String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString();
        JsonNode n=MAPPER.readTree(text);
        // Keep the canonical scalar/integer/no-null domain check without allocating another JSON copy.
        WRITER.validateDomain(n); return n;
    }
    public static JsonNode read(Path p, long max) throws IOException {
        if (max<0 || max>=Integer.MAX_VALUE || Files.size(p)>max) throw new IOException("JSON byte cap exceeded");
        try(var input=Files.newInputStream(p)) {
            byte[] bytes=input.readNBytes((int)max+1);
            if(bytes.length>max)throw new IOException("JSON byte cap exceeded");
            return parse(bytes);
        }
    }
    public static void writeNew(Path p, JsonNode n) throws IOException {
        Files.write(p,bytes(n),StandardOpenOption.CREATE_NEW);
    }
    /** Bounded strict UTF-8 tree intake without a whole-document byte/string buffer. */
    public static JsonNode readStream(Path p,long cap)throws IOException {
        return readBoundStream(p,cap,null);
    }
    /** Integrity is checked on exactly the bytes consumed, before returning any graph. */
    static JsonNode readBoundStream(Path p,long cap,Written expected)throws IOException {
        if(Files.size(p)>cap)throw new IOException("JSON byte cap exceeded");
        var digest=org.jsparser.common.Hashing.digest();long[] consumed={0};
        try(var raw=new java.io.BufferedInputStream(Files.newInputStream(p))) {
            raw.mark(3);int a=raw.read(),b=raw.read(),c=raw.read();raw.reset();
            if(a==239&&b==187&&c==191)throw new IOException("JSON BOM is not permitted");
            var bounded=new java.io.FilterInputStream(raw){long count;
                public int read()throws IOException{int v=in.read();if(v>=0){if(++count>cap)throw new IOException("JSON byte cap exceeded");digest.update((byte)v);consumed[0]++;}return v;}
                public int read(byte[] b,int o,int l)throws IOException{int n=in.read(b,o,l);if(n>0){if((count+=n)>cap)throw new IOException("JSON byte cap exceeded");digest.update(b,o,n);consumed[0]+=n;WorkProgress.unit();}return n;}};
            var decoder=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
            JsonNode n=MAPPER.readTree(new java.io.InputStreamReader(bounded,decoder));
            if(expected!=null&&(expected.bytes()!=consumed[0]||!expected.sha256().equals(HexFormat.of().formatHex(digest.digest()))))throw new IOException("RECOVERY_MEMBER_INTEGRITY:"+p);
            WRITER.validateDomain(n);return n;
        }
    }
    /** Exact canonical equality to mutable stored bytes, with constant extra buffer space. */
    public static Written compareStream(Path p,JsonNode expected,long cap)throws IOException {
        var digest=org.jsparser.common.Hashing.digest();long[] count={0};
        try(var input=new java.io.BufferedInputStream(Files.newInputStream(p))) {
            WRITER.writeTo(expected,new OutputStream(){
                public void write(int v)throws IOException{if(++count[0]>cap||input.read()!=(v&255))throw new IOException("ROLE_CANONICAL_BYTES:"+p);digest.update((byte)v);}
                public void write(byte[] b,int o,int l)throws IOException{byte[] read=new byte[Math.min(l,8192)];for(int i=0;i<l;){int n=input.readNBytes(read,0,Math.min(read.length,l-i));if(n==0||(count[0]+=n)>cap)throw new IOException("ROLE_CANONICAL_BYTES:"+p);for(int j=0;j<n;j++)if(read[j]!=b[o+i+j])throw new IOException("ROLE_CANONICAL_BYTES:"+p);digest.update(read,0,n);i+=n;}}
            });
            if(input.read()!=-1)throw new IOException("ROLE_TRAILING_BYTES:"+p);
        }
        return new Written(count[0],HexFormat.of().formatHex(digest.digest()));
    }
    public record Written(long bytes, String sha256) {}
    /** Same canonical stream, bounded and hashed without retaining a whole output byte array. */
    public static Written writeNewBounded(Path p, JsonNode n, long cap) throws IOException {
        if(cap<0)throw new IllegalArgumentException("DEVELOPMENT_OUTPUT_CAP");
        java.security.MessageDigest digest;
        try { digest=java.security.MessageDigest.getInstance("SHA-256"); }
        catch(java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        long[] count={0};
        try(var progress=WorkProgress.begin("canonical_serialization",-1);OutputStream file=Files.newOutputStream(p,StandardOpenOption.CREATE_NEW)) {
            OutputStream bounded=new OutputStream() {
                @Override public void write(int value)throws IOException {write(new byte[]{(byte)value},0,1);}
                @Override public void write(byte[] bytes,int offset,int length)throws IOException {
                    if(length>cap-count[0])throw new IOException("DEVELOPMENT_OUTPUT_CAP");
                    file.write(bytes,offset,length);digest.update(bytes,offset,length);count[0]+=length;progress.add(length);
                }
            };
            WRITER.writeTo(n,bounded);
            progress.complete();
        }
        return new Written(count[0],HexFormat.of().formatHex(digest.digest()));
    }
    public static void removeIf(ArrayNode array,java.util.function.Predicate<JsonNode> predicate) {
        for(int i=array.size()-1;i>=0;i--)if(predicate.test(array.get(i)))array.remove(i);
    }
}
