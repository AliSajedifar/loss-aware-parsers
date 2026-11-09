package org.jsparser;

import java.lang.management.*;
import java.util.*;
import java.io.*;
import java.nio.file.*;
import java.util.regex.*;

/** Finite rolling guard for owned, instrumented jobs. Operational only. No forced GC. */
final class HeapHealth {
    record Sample(long ms,long gcMs,long work,long used,long max,long freeHost){}
    static final class Rule {
        final Deque<Sample> window=new ArrayDeque<>();double bestRate;long badSince=-1;
        boolean accept(Sample current){
            window.addLast(current);while(window.size()>1&&current.ms-window.peekFirst().ms>31000)window.removeFirst();
            Sample first=window.peekFirst();long elapsed=current.ms-first.ms;if(elapsed<29000)return false;
            double pause=(current.gcMs-first.gcMs)/(double)elapsed,rate=(current.work-first.work)*1000.0/elapsed;
            bestRate=Math.max(bestRate,rate);boolean pressure=current.freeHost>=0&&current.freeHost<(256L<<20);
            boolean unreclaimed=current.used>=first.used-current.max/100;
            boolean unproductive=rate<=Math.max(1,bestRate*.10)||pause>=.95;
            boolean bad=pause>=.80&&current.used>=current.max*.94&&unreclaimed&&unproductive;
            if(!bad){badSince=-1;return false;}if(badSince<0)badSince=current.ms;
            return current.ms-badSince>=(pressure?30000:60000);
        }
    }
    private static boolean started;private static volatile String stop;
    private static final PauseLog pauses=new PauseLog();
    /** Sum only JDK unified-log Pause durations; concurrent-cycle elapsed time is excluded. */
    static final class PauseLog {
        private static final Pattern PAUSE=Pattern.compile(".*\\bPause\\b.* ([0-9.]+)ms$");
        long offset;double millis;
        long read(Path path)throws IOException {
            if(!Files.exists(path))return (long)millis;
            try(RandomAccessFile file=new RandomAccessFile(path.toFile(),"r")){
                if(file.length()<offset)offset=0;file.seek(offset);long limit=offset+(1L<<20);
                while(file.getFilePointer()<file.length()&&file.getFilePointer()<limit){long start=file.getFilePointer();String line=file.readLine();long end=file.getFilePointer();file.seek(end-1);int last=file.read();if(last!='\n'){file.seek(start);break;}var match=PAUSE.matcher(line);if(match.matches())millis+=Double.parseDouble(match.group(1));}
                offset=file.getFilePointer();
            }return (long)millis;
        }
    }
    static synchronized void start(){
        if(started||!Boolean.getBoolean("jsparser.heap_health"))return;if(System.getProperty("jsparser.gc_log")==null)throw new IllegalStateException("HEAP_HEALTH_REQUIRES_GC_LOG");started=true;
        Thread guard=new Thread(()->{Rule rule=new Rule();while(true){try{Thread.sleep(1000);Sample s=sample();if(rule.accept(s)){stop="SUSTAINED_UNPRODUCTIVE_GC";System.err.println("R14_HEAP_HEALTH_CANCEL "+WorkProgress.ATTEMPT+" "+s);return;}}catch(InterruptedException e){return;}}},"parser-heap-health");guard.setDaemon(true);guard.start();
    }
    static void check(){if(stop!=null)throw new IllegalStateException(stop);}
    static Sample sample(){
        long gcMs=0,latest=-1,used=ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
        Set<String> heapPools=new HashSet<>();for(var pool:ManagementFactory.getMemoryPoolMXBeans())if(pool.getType()==MemoryType.HEAP)heapPools.add(pool.getName());
        for(var gc:ManagementFactory.getGarbageCollectorMXBeans()){
            if(gc instanceof com.sun.management.GarbageCollectorMXBean extended){var info=extended.getLastGcInfo();if(info!=null&&info.getEndTime()>latest){latest=info.getEndTime();used=0;for(var e:info.getMemoryUsageAfterGc().entrySet())if(heapPools.contains(e.getKey()))used+=e.getValue().getUsed();}}
        }
        try{gcMs=pauses.read(Path.of(System.getProperty("jsparser.gc_log")));}catch(IOException e){stop="GC_TELEMETRY_FAILED";System.err.println(stop+": "+e);}
        long free=-1;if(ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os)free=os.getFreeMemorySize();
        return new Sample(System.nanoTime()/1000000,gcMs,WorkProgress.globalCompleted,used,Runtime.getRuntime().maxMemory(),free);
    }
}
