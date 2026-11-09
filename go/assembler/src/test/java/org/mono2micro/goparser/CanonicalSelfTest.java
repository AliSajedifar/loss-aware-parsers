package org.mono2micro.goparser;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static org.mono2micro.goparser.Json.*;

/** Literal byte oracles at both buffer boundaries; independent of buffer policy. */
public final class CanonicalSelfTest {
    public static void main(String[] args) throws Exception { run(); }
    static void run() throws Exception {
        for(int length : new int[]{0, 237, 253, 254, 255, 256, 257, 65533, 65535, 65536, 65537, 131077}) {
            String padding="x".repeat(length);
            var value=obj("z",-9007199254740991L,"a",padding+"é😀\n\t\u0001\\\"");
            byte[] expected=("{\"a\":\""+padding+"é😀\\n\\t\\u0001\\\\\\\"\",\"z\":-9007199254740991}").getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream bulk=new ByteArrayOutputStream();WRITER.writeTo(value,bulk);
            if(!Arrays.equals(bytes(value),expected)||!Arrays.equals(bulk.toByteArray(),expected))throw new AssertionError("buffer boundary "+length);
            WRITER.validate(value);
        }
        try { WRITER.writeTo(obj("s","x".repeat(70000)),new OutputStream(){public void write(int b)throws IOException{throw new IOException("injected write failure");}public void write(byte[] b,int o,int l)throws IOException{throw new IOException("injected write failure");}});throw new AssertionError("accepted broken output"); }
        catch(UncheckedIOException expected){if(!expected.getCause().getMessage().equals("injected write failure"))throw expected;}
        try { read("{\"\\ud800\":1}".getBytes(StandardCharsets.UTF_8));throw new AssertionError("accepted broken key pair"); }
        catch(com.fasterxml.jackson.core.JsonParseException expected){if(!expected.getMessage().contains("Broken surrogate pair in field name"))throw expected;}
        for(String key:new String[]{"\ud800", "\udc00"}) {
            try { WRITER.validate(obj(key,1));throw new AssertionError("accepted malformed key"); }
            catch(IllegalArgumentException expected){if(!expected.getMessage().contains("Unpaired"))throw expected;}
        }
        try { read("{\"\\udc00\":1}".getBytes(StandardCharsets.UTF_8));throw new AssertionError("accepted low key surrogate"); }
        catch(com.fasterxml.jackson.core.JsonParseException expected){if(!expected.getMessage().contains("Unexpected low surrogate in field name"))throw expected;}
        for(String json:new String[]{"{\"a\":\"\\udc00\"}"}) {
            try { read(json.getBytes(StandardCharsets.UTF_8));throw new AssertionError("accepted unpaired surrogate"); }
            catch(IllegalArgumentException expected){if(!expected.getMessage().contains("Unpaired"))throw expected;}
        }
        try { read(new byte[]{'{','"','a','"',':','"',(byte)0xc3, '"','}'});throw new AssertionError("accepted malformed UTF-8"); }
        catch(IllegalArgumentException expected){if(!expected.getMessage().contains("SHAPE: invalid UTF-8"))throw expected;}
        System.out.println("PASS canonical exact bytes, small/bulk boundaries, keys, UTF-8 and write failure");
    }
}
