package org.jsparser;

/** Invocation-local operational envelopes. They are never source/scientific configuration. */
public final class ResourceLimits {
    private ResourceLimits() {}
    public static long value(String name,long fallback,long maximum) {
        String text=System.getProperty("jsparser.resources."+name);
        long value=text==null?fallback:Long.parseLong(text);
        if(value<1||value>maximum)throw new IllegalArgumentException("RESOURCE_LIMIT:"+name);
        return value;
    }
    public static long bytes(String name,long fallback){return value(name,fallback,9_007_199_254_740_991L);}
    public static int integer(String name,int fallback){return Math.toIntExact(value(name,fallback,Integer.MAX_VALUE-1));}
    public static long inputFile(){return value("input_file_bytes",512L<<10,Integer.MAX_VALUE-1);}
    public static long inputCollection(){return bytes("input_collection_bytes",4L<<20);}
    public static int manifest(){return integer("manifest_bytes",1<<20);}
    public static int frozenManifest(){return integer("frozen_manifest_bytes",16<<20);}
    public static int entries(){return integer("input_entries",4096);}
    public static int depth(){return integer("input_depth",32);}
    public static int nodeMiB(){return integer("node_old_space_mib",512);}
    public static int phaseMs(){return integer("worker_phase_ms",120000);}
    public static int launcherMs(){return integer("launcher_ms",300000);}
    public static long logBytes(){return bytes("log_bytes",1<<20);}
    private static final java.util.Map<String,Long> observed=new java.util.HashMap<>();
    public static void progress(String phase,long completed){
        long previous=observed.getOrDefault(phase,0L);if(completed>previous){observed.put(phase,completed);try(var pass=WorkProgress.begin("completed_"+phase,completed)){pass.add(completed-previous);}}
        if(Boolean.getBoolean("jsparser.progress"))System.out.println("R14_PROGRESS "+phase+" "+completed);
    }
}
