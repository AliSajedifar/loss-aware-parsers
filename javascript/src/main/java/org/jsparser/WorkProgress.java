package org.jsparser;

import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Operational completed-work counters; never used in semantic IDs or canonical facts. */
final class WorkProgress {
    private WorkProgress() {}
    static final String ATTEMPT=System.getProperty("jsparser.attempt")!=null?System.getProperty("jsparser.attempt"):ProcessHandle.current().pid()+"-"+Long.toHexString(System.nanoTime());
    static final ThreadLocal<Pass> CURRENT=new ThreadLocal<>();
    static GraphSpill store;
    static long nextPass, sequence, lastWrite;static volatile long globalCompleted;
    static final long INTERVAL_NS=1_000_000_000L;
    static Pass begin(String phase,long total){return new Pass(phase,total);}
    static void unit(){Pass p=CURRENT.get();if(p!=null)p.add(1);}
    /** Count a row only when its consumer reaches the next iteration boundary.
     * A break or exception leaves the last row conservatively uncounted. */
    static <T> Iterable<T> completedRows(Iterable<T> rows){
        Pass pass=CURRENT.get();if(pass==null)return rows;
        return ()->new Iterator<>(){
            final Iterator<T> source=rows.iterator();boolean pending;
            private void completed(){if(pending){pending=false;pass.add(1);}}
            public boolean hasNext(){completed();return source.hasNext();}
            public T next(){completed();T row=source.next();pending=true;return row;}
        };
    }
    static final class Pass implements AutoCloseable {
        final long id=++nextPass,total,started=System.nanoTime();final String phase;final Pass parent=CURRENT.get();long completed;boolean successful;
        Pass(String phase,long total){this.phase=phase;this.total=total;HeapHealth.start();HeapHealth.check();CURRENT.set(this);emit(this,"START",true);}
        void add(long n){if(n<0)throw new IllegalArgumentException("NEGATIVE_WORK");HeapHealth.check();completed+=n;globalCompleted+=n;if((completed&127)==0||n>=4096)emit(this,"WORK",false);}
        void complete(){successful=true;}
        public void close(){try{emit(this,successful?"COMPLETE":"EXIT",true);}finally{CURRENT.set(parent);}}
    }
    static void emit(Pass p,String state,boolean force){
        String path=System.getProperty("jsparser.progress.file");if(path==null)return;
        long now=System.nanoTime();if(!force&&now-lastWrite<INTERVAL_NS)return;
        lastWrite=now;GraphSpill s=store;
        if(force)IndexTelemetry.record(p.phase+":"+state,null,null,null);
        // Fixed columns, bounded row, no graph-backed JSON allocation or graph reads.
        String row=String.join("\t","R14_WORK_V1",ATTEMPT,Long.toString(p.id),p.phase,Long.toString(++sequence),Long.toString(p.completed),Long.toString(p.total),Long.toString(globalCompleted),Instant.now().toString(),state,
            Long.toString(s==null?0:s.read),Long.toString(s==null?0:s.written),Long.toString(s==null?0:s.loads),Long.toString(s==null?0:s.evictions),Long.toString(s==null?0:s.residentBytes),Long.toString((now-p.started)/1_000_000))+"\n";
        try {Path target=Path.of(path),tmp=Path.of(path+".tmp");Files.writeString(tmp,row);replace(tmp,target);
            Path history=Path.of(path+".history.tsv");if((state.equals("COMPLETE")||state.equals("EXIT"))&&(!Files.exists(history)||Files.size(history)<4L*1024*1024))Files.writeString(history,row,StandardOpenOption.CREATE,StandardOpenOption.APPEND);
        }catch(IOException e){throw new UncheckedIOException("PROGRESS_TRANSPORT_FAILED",e);}
    }
    private static void replace(Path from,Path to)throws IOException {
        // Windows readers/scanners can briefly deny a replace. Never count a retry as work.
        // Keep a finite one-second transport budget; persistent failure remains explicit.
        long deadline=System.nanoTime()+1_000_000_000L;
        while(true)try{Files.move(from,to,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);return;}
        catch(AccessDeniedException busy){if(System.nanoTime()>=deadline)throw busy;try{Thread.sleep(20);}catch(InterruptedException stop){Thread.currentThread().interrupt();throw new IOException("PROGRESS_TRANSPORT_INTERRUPTED",stop);}}
    }
}
