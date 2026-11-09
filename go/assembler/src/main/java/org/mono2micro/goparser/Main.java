package org.mono2micro.goparser;

import java.nio.file.Path;
import java.nio.file.Files;

public final class Main {
    public static void main(String[] args) {
        try {
            if(args.length==4&&args[0].equals("assemble"))new Assembler().assemble(Path.of(args[1]).toAbsolutePath(),Path.of(args[2]).toAbsolutePath(),args[3]);
            else if(args.length==2&&args[0].equals("validate"))Assembler.validateBundle(Path.of(args[1]));
            else if(args.length==4&&args[0].equals("validate-file")) {
                var report=Validator.report(Files.readAllBytes(Path.of(args[2])),Json.read(Path.of(args[1])));
                Json.write(Path.of(args[3]),report);
                if(!Json.str(report,"status").equals("VALID"))System.exit(1);
            }
            else throw new IllegalArgumentException("Usage: assemble FACTS_DIR NEW_OUTPUT_DIR ASSEMBLER_SOURCE_SHA256 | validate NATIVE_DIR | validate-file INPUT_JSON NATIVE_JSON NEW_REPORT_JSON");
        } catch(Exception e){System.err.println(e.getMessage());System.exit(1);}
    }
    private Main() {}
}
