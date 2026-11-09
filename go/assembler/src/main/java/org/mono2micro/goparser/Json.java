package org.mono2micro.goparser;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.mono2micro.parser.serialization.CanonicalJsonWriter;

final class Json {
    static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    static final CanonicalJsonWriter WRITER = new CanonicalJsonWriter();
    static JsonNode read(byte[] bytes) throws IOException {
        require(bytes.length > 0 && !(bytes.length >= 3 && bytes[0] == (byte)0xef && bytes[1] == (byte)0xbb && bytes[2] == (byte)0xbf), "SHAPE", "empty/BOM JSON");
        // REPORT prevents Jackson's replacement behavior from accepting malformed UTF-8.
        try (var reader=new java.io.InputStreamReader(new java.io.ByteArrayInputStream(bytes),java.nio.charset.StandardCharsets.UTF_8.newDecoder())) {
            char[] buffer=new char[8192]; while(reader.read(buffer)!=-1) { /* Validate without a document-sized character copy. */ }
        }
        catch (java.nio.charset.CharacterCodingException e) { throw new IllegalArgumentException("SHAPE: invalid UTF-8", e); }
        JsonNode node = MAPPER.readTree(bytes);
        WRITER.validate(node); // Same strict scalar/key checks without retaining bytes or a bulk-file buffer.
        return node;
    }
    static JsonNode read(Path path) throws IOException { return read(Files.readAllBytes(path)); }
    static ObjectNode obj(Object... values) {
        ObjectNode o = MAPPER.createObjectNode();
        for (int i=0;i<values.length;i+=2) o.set((String)values[i], node(values[i+1]));
        return o;
    }
    private static JsonNode node(Object value) {
        if(value instanceof JsonNode n)return n;
        if(value instanceof Collection<?> rows){ArrayNode a=array();for(Object row:rows)a.add(node(row));return a;}
        return MAPPER.valueToTree(value);
    }
    static ArrayNode array() { return MAPPER.createArrayNode(); }
    static byte[] bytes(JsonNode n) { return WRITER.write(n); }
    static String token(JsonNode n) { return new String(bytes(n), java.nio.charset.StandardCharsets.UTF_8); }
    static void write(Path path, JsonNode n) throws IOException {
        try(var output=Files.newOutputStream(path,StandardOpenOption.CREATE_NEW)){WRITER.writeTo(n,output);}
    }
    static String str(JsonNode n, String field) {
        require(n.has(field) && n.get(field).isTextual(), "SHAPE", "expected string: " + field);
        return n.get(field).textValue();
    }
    static long number(JsonNode n, String field) {
        require(n.has(field) && n.get(field).isIntegralNumber(), "SHAPE", "expected integer: " + field);
        return n.get(field).longValue();
    }
    static void shape(JsonNode n, String required, String optional) {
        require(n != null && n.isObject(), "SHAPE", "expected object");
        Set<String> fields = new HashSet<>();
        for (String s : (required + " " + optional).split(" +")) if (!s.isEmpty()) fields.add(s);
        n.fieldNames().forEachRemaining(s -> require(fields.contains(s), "SHAPE", "unknown field " + s));
        for (String s : required.split(" +")) if (!s.isEmpty()) require(n.has(s), "SHAPE", "missing " + s);
    }
    static void oneOf(String value, String choices) { require(Arrays.asList(choices.split("\\|")).contains(value), "SHAPE", "unknown discriminator " + value); }
    static void require(boolean b, String code, String detail) { if (!b) throw new IllegalArgumentException(code + ": " + detail); }
    static void equal(JsonNode actual, JsonNode expected, String code, String detail) { require(Objects.equals(actual,expected),code,detail); }
    static boolean hash(String s) { return s.matches("[0-9a-f]{64}"); }
    private Json() {}
}
