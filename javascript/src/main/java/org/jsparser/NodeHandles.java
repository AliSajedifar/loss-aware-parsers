package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** Dense, store-qualified handles. Stored values never root their Java wrappers. */
final class NodeHandles extends AbstractList<JsonNode> implements AutoCloseable {
    static final int BLOCK=4096;
    private final List<long[]> blocks=new ArrayList<>();
    private final List<GraphSpill> stores=new ArrayList<>();
    private final List<JsonNode> ordinary=new ArrayList<>();
    private int count;
    public int size(){return count;}
    private long handle(JsonNode node){
        Objects.requireNonNull(node);long handle;
        if(node==com.fasterxml.jackson.databind.node.BooleanNode.TRUE)handle=-1L;
        else if(node instanceof GraphSpill.Stored stored){int store=stores.indexOf(stored.store());if(store<0){store=stores.size();stores.add(stored.store());}handle=((long)(store+1)<<32)|(stored.storeId()&0xffffffffL);}
        else {handle=ordinary.size();ordinary.add(node);}
        return handle;
    }
    public boolean add(JsonNode node){long handle=handle(node);if(count%BLOCK==0)blocks.add(new long[4]);int block=count/BLOCK,slot=count%BLOCK;long[] data=blocks.get(block);if(slot==data.length){data=Arrays.copyOf(data,Math.min(BLOCK,data.length*2));blocks.set(block,data);}data[slot]=handle;count++;return true;}
    public JsonNode set(int index,JsonNode node){Objects.requireNonNull(node);JsonNode old=get(index);if(GraphSpill.sameValue(old,node))return old;long prior=blocks.get(index/BLOCK)[index%BLOCK];if((prior>>>32)==0){if(!(node instanceof GraphSpill.Stored)&&node!=com.fasterxml.jackson.databind.node.BooleanNode.TRUE){ordinary.set((int)prior,node);return old;}ordinary.set((int)prior,null);}blocks.get(index/BLOCK)[index%BLOCK]=handle(node);return old;}
    public JsonNode get(int index){Objects.checkIndex(index,count);long h=blocks.get(index/BLOCK)[index%BLOCK];if(h==-1)return com.fasterxml.jackson.databind.node.BooleanNode.TRUE;int store=(int)(h>>>32);return store==0?ordinary.get((int)h):stores.get(store-1).node((int)h);}
    long capacityBytes(){long bytes=0;for(long[] block:blocks)bytes+=block.length*8L;return bytes;}
    int ordinaryRoots(){int count=0;for(JsonNode n:ordinary)if(n!=null)count++;return count;}
    public void close(){blocks.clear();stores.clear();ordinary.clear();count=0;}
}
