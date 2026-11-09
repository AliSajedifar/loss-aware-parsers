package org.jsparser;
import java.nio.file.*;
/** Produce/validate/resume/verify-package all run under the ordinary bounded launcher. */
public final class PackageCli {
    public static void main(String[] args)throws Exception {
        if(args.length<4)throw new IllegalArgumentException("PackageCli <produce|checkpoint|validate|resume|recover|verify-package> <project> <input-manifest|oracle> <attempt-dir> [retry-cause] [recovery-dir]");
        Path project=Path.of(args[1]).toAbsolutePath().normalize(),attempt=Path.of(args[3]).toAbsolutePath().normalize();
        try(var graph=java.util.Set.of("produce","checkpoint").contains(args[0])?null:GraphSpill.configured(project);var scope=graph==null?null:graph.activate()) {
        switch(args[0]) {
            case "produce","checkpoint" -> {
                try{Main.main(new String[]{project.toString(),args[2],attempt.toString(),args[0].equals("produce")?"--package":"--checkpoint"});}
                catch(RecoverySnapshot.Saved saved){System.out.println(saved.getMessage());}
                catch(PackageDelivery.CheckpointReady ready){
                    if(!args[0].equals("checkpoint"))throw ready;
                    var cp=PackageDelivery.verifyCheckpoint(project,attempt,PackageInput.capture(project,args[2]));
                    Json.writeNew(attempt.resolve("checkpoint-result.json"),Json.obj("status","CHECKPOINT_READY_NOT_PUBLISHED","boundary",cp.path("boundary"),"semantic_member",cp.path("semantic_member"),"native_intake","NOT_EXECUTED","m6","NOT_QUALIFIED"));
                    System.out.println("CHECKPOINT_READY_NOT_PUBLISHED");
                }
            }
            case "estimate" -> PackageEstimate.run(Path.of(args[2]),attempt);
            case "recover" -> {
                if(graph==null)throw new IllegalArgumentException("RECOVERY_REQUIRES_BOUNDED_GRAPH_CONFIGURATION");
                if(args.length<6)throw new IllegalArgumentException("recover requires retry cause and private snapshot directory");
                RecoverySnapshot.recover(project,args[2],Path.of(args[5]).toAbsolutePath().normalize(),attempt,args[4]);
            }
            case "resume" -> new PackageDelivery(project,attempt).resume(PackageInput.capture(project,args[2]),args.length>4?args[4]:"");
            case "validate" -> System.out.println(Json.canonical(PackageReader.validate(project,attempt,false)));
            case "verify-package" -> {
                var result=PackageReader.validate(project,attempt,true);
                System.out.println(Json.canonical(result));
                if(!result.path("status").asText().equals("PUBLISHED_VERIFIED"))
                    throw new IllegalStateException(result.path("status").asText()+":"+result.path("cause").asText());
            }
            default -> throw new IllegalArgumentException("UNKNOWN_PACKAGE_OPERATION");
        }
        if(graph!=null)graph.snapshot();
        }
    }
}
