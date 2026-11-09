package org.jsparser;
import java.nio.file.*;
/** Fresh JVM control: instrumentation counts actual construction, worker and resolver entries. */
public final class DurableRecoveryDriver {
    public static void main(String[] args)throws Exception {
        if(args.length>3&&args[3].equals("save")){
            System.setProperty("jsparser.recovery.stop_after_save","true");
            PackageCli.main(new String[]{"produce",args[0],"oracle",args[1]});
            Json.writeNew(Path.of(args[1]+".calls.json"),Json.obj("worker_calls",WorkerSession.runCalls,"analysis_calls",DevelopmentAnalysis.analysisCalls,"resolver_calls",NativeResolver.resolveCalls,"core_validation_calls",NativeValidation.coreInvocations));return;
        }
        PackageCli.main(new String[]{"recover",args[0],"oracle",args[1],"Controlled interruption immediately after raw snapshot closure",args[2]});
        Json.writeNew(Path.of(args[1]).resolve("control-calls.json"),Json.obj("worker_calls",WorkerSession.runCalls,"analysis_calls",DevelopmentAnalysis.analysisCalls,"resolver_calls",NativeResolver.resolveCalls,"core_validation_calls",NativeValidation.coreInvocations));
    }
}
