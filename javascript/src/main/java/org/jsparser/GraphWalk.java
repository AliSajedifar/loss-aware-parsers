package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.function.Consumer;

/** Invocation-local context-free traversal. Never use for path/occurrence validation. */
final class GraphWalk {
    static final class Seen {
        final IdentityHashMap<GraphSpill,BitSet> stored=new IdentityHashMap<>();
        final Set<JsonNode> ordinary=Collections.newSetFromMap(new IdentityHashMap<>());
        boolean add(JsonNode n){if(n instanceof GraphSpill.Stored s){BitSet bits=stored.computeIfAbsent(s.store(),ignored->new BitSet());if(bits.get(s.storeId()))return false;bits.set(s.storeId());return true;}return ordinary.add(n);}
        long storedCount(){long count=0;for(BitSet bits:stored.values())count+=bits.cardinality();return count;}
        long bitsetBytes(){long bytes=0;for(BitSet bits:stored.values())bytes+=bits.size()/8L;return bytes;}
    }
    // Only scalar evidence survives a walk; never root the visited graph for telemetry.
    static long lastStoredCount,lastBitsetBytes,lastOrdinaryCount;
    static long lastLocalChunks,lastLocalPages;
    private static final class Pending {
        final GraphSpill store;final BitSet seen=new BitSet(),nodes=new BitSet(),pages=new BitSet();
        Pending(GraphSpill store){this.store=store;}
        void add(int id){if(!seen.get(id)){seen.set(id);nodes.set(id);pages.set(id/GraphSpill.WIDTH);}}
    }
    /** Context-free mutation only. Visit physical containers once, batched by backing page.
     * Validation must still traverse public occurrences, even if an entity ID is repeated. */
    static long local(JsonNode root,String phase,Consumer<JsonNode> visit){
        Map<GraphSpill,Pending> stores=new IdentityHashMap<>();
        Set<JsonNode> seen=Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<JsonNode> ordinary=new ArrayDeque<>();long count=0,chunks=0,pages=0;
        Consumer<JsonNode> enqueue=n->{if(!n.isContainerNode())return;if(n instanceof GraphSpill.Stored s)stores.computeIfAbsent(s.store(),Pending::new).add(s.storeId());else if(seen.add(n))ordinary.addLast(n);};
        enqueue.accept(root);
        try(var progress=WorkProgress.begin(phase,-1)){
            while(true){
                while(!ordinary.isEmpty()){JsonNode n=ordinary.removeFirst();visit.accept(n);count++;progress.add(1);for(JsonNode child:n)enqueue.accept(child);}
                Pending pending=stores.values().stream().filter(p->!p.pages.isEmpty()).findFirst().orElse(null);if(pending==null)break;
                int page=pending.pages.nextSetBit(0),start=page*GraphSpill.WIDTH,end=start+GraphSpill.WIDTH;
                pending.pages.clear(page);pages++;
                try(var pin=pending.store.pinPage(page)){
                    // Rescan this bounded page to include backward edges discovered in the callback.
                    for(int id=pending.nodes.nextSetBit(start);id>=start&&id<end;id=pending.nodes.nextSetBit(start)){
                        pending.nodes.clear(id);
                        if(pending.store.type(id)!=3){visit.accept(pending.store.node(id));count++;}else chunks++;
                        pending.store.localChildren(id,enqueue,pending::add);progress.add(1);
                    }
                    pending.pages.clear(page);
                }
            }
            progress.complete();
        }finally{
            lastStoredCount=stores.values().stream().mapToLong(p->p.seen.cardinality()).sum()-chunks;
            lastBitsetBytes=stores.values().stream().mapToLong(p->(p.seen.size()+p.nodes.size()+p.pages.size())/8L).sum();
            lastOrdinaryCount=seen.size();lastLocalChunks=chunks;lastLocalPages=pages;
        }
        return count;
    }
    static long unique(JsonNode root,String phase,Consumer<JsonNode> visit){
        Seen seen=new Seen();long count=0;
        try(var progress=WorkProgress.begin(phase,-1)){
            Deque<Iterator<JsonNode>> stack=new ArrayDeque<>();stack.push(Collections.singleton(root).iterator());
            while(!stack.isEmpty()){
                Iterator<JsonNode> cursor=stack.peek();if(!cursor.hasNext()){stack.pop();continue;}
                JsonNode node=cursor.next();if(!node.isContainerNode()||!seen.add(node))continue;
                visit.accept(node);count++;progress.add(1);stack.push(node.elements());
            }
            progress.complete();
        }finally{lastStoredCount=seen.storedCount();lastBitsetBytes=seen.bitsetBytes();lastOrdinaryCount=seen.ordinary.size();}return count;
    }
}
