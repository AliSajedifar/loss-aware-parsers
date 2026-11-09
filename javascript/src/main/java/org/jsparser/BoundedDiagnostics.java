package org.jsparser;
import java.io.*;
import java.nio.file.*;

/** Drain owned diagnostic pipes into two bounded files; output volume is not a failure. */
final class BoundedDiagnostics implements AutoCloseable {
    private final InputStream input;private final Thread pump;private volatile IOException failure;
    BoundedDiagnostics(InputStream input,Path path,long cap){
        this.input=input;if(cap<1)throw new IllegalArgumentException("DIAGNOSTIC_CAP");
        pump=new Thread(()->{
            OutputStream output=null;
            try(input){
                output=Files.newOutputStream(path,StandardOpenOption.CREATE_NEW);byte[] buffer=new byte[8192];long size=0;
                for(int n;(n=input.read(buffer))!=-1;){int offset=0;while(offset<n){
                    if(size==cap){output.close();Files.move(path,Path.of(path+".previous"),StandardCopyOption.REPLACE_EXISTING);output=Files.newOutputStream(path,StandardOpenOption.CREATE_NEW);size=0;}
                    int count=(int)Math.min(n-offset,cap-size);output.write(buffer,offset,count);offset+=count;size+=count;
                }output.flush();}
            }catch(IOException e){failure=e;}finally{if(output!=null)try{output.close();}catch(IOException e){failure=e;}}
        },"owned-diagnostic-drain");pump.setDaemon(true);pump.start();
    }
    void check()throws IOException{if(failure!=null)throw new IOException("DIAGNOSTIC_TRANSPORT_FAILED",failure);}
    void finish()throws IOException,InterruptedException{pump.join();check();}
    public void close()throws IOException{input.close();}
}
