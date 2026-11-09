package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.lang.ref.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Private invocation-local backing for cold native JSON containers. Not a checkpoint or public format. */
final class GraphSpill implements AutoCloseable {
    static final int WIDTH=64, MAGIC=0x52313447;
    final Path directory,file;
    final RandomAccessFile disk;
    final int cachePages;
    private int pinnedPage=-1;
    final long diskCap, cacheByteCap;
    long residentBytes, peakResidentBytes, maxPageBytes, cacheHits, skippedWrites, mutationVersion;
    final List<Page> pages=new ArrayList<>();
    final LinkedHashMap<Integer,Data> cache=new LinkedHashMap<>(16,.75f,true);
    // Identity is (store,id), not wrapper identity. Bound weak-reference metadata too.
    // Evicted wrappers still read/write the same backing record and observe every alias mutation.
    static final int LIVE_LIMIT=8192;
    final Map<Integer,Ref> live=new LinkedHashMap<>();
    final ReferenceQueue<JsonNode> collected=new ReferenceQueue<>();
    final IdentityHashMap<JsonNode,Integer> externalIds=new IdentityHashMap<>();
    final List<JsonNode> external=new ArrayList<>();
    final Factory factory=new Factory();
    long written,read,loads,evictions,readIoNanos,writeIoNanos;int containers;boolean closed;
    static final class Page {int count,length;long offset=-1;byte[] digest;final byte[] types=new byte[WIDTH];}
    static final int CHUNK=128;
    static final class Segments {int size;final ArrayList<Integer> chunks=new ArrayList<>();}
    static final class Data {final Object[] slots=new Object[WIDTH];boolean dirty;long weight=512;}
    static boolean sameValue(JsonNode a,JsonNode b) {
        if(a==b)return true;
        if(a instanceof Stored x && b instanceof Stored y)return x.store()==y.store()&&x.storeId()==y.storeId();
        return a!=null&&b!=null&&!a.isContainerNode()&&!b.isContainerNode()&&a.equals(b);
    }
    private static long valueWeight(JsonNode n){return n.isTextual()?48L+2L*n.textValue().length():32;}
    private static long weight(Object slot){
        if(slot==null)return 0;
        if(slot instanceof Segments a)return 48L+24L*a.chunks.size();
        if(slot instanceof Map<?,?> m){long bytes=64;for(var e:m.entrySet())bytes+=72+2L*((String)e.getKey()).length()+valueWeight((JsonNode)e.getValue());return bytes;}
        long bytes=32;for(Object n:(List<?>)slot)bytes+=8+valueWeight((JsonNode)n);return bytes;
    }
    private void changed(int id,long before){Data d=cache.get(id/WIDTH);if(d==null)throw new IllegalStateException("GRAPH_MUTATION_EVICTED");long delta=weight(d.slots[id%WIDTH])-before;d.weight+=delta;residentBytes+=delta;d.dirty=true;mutationVersion++;peakResidentBytes=Math.max(peakResidentBytes,residentBytes);trim(id/WIDTH);}
    private void trim(int protectedPage){
        try {while(cache.size()>cachePages||residentBytes>cacheByteCap&&cache.size()>1){var it=cache.entrySet().iterator();Map.Entry<Integer,Data> eldest=null;while(it.hasNext()){var candidate=it.next();if(candidate.getKey()!=protectedPage&&candidate.getKey()!=pinnedPage){eldest=candidate;break;}}if(eldest==null)break;save(eldest.getKey(),eldest.getValue());residentBytes-=eldest.getValue().weight;it.remove();evictions++;}}
        catch(IOException e){throw new UncheckedIOException(e);}
    }
    static final class Ref extends WeakReference<JsonNode> {final int id;Ref(int id,JsonNode n,ReferenceQueue<JsonNode> q){super(n,q);this.id=id;}}
    interface Stored {int storeId();GraphSpill store();}
    /** At most one pinned page plus the active child page, including with a one-page cache. */
    final class PagePin implements AutoCloseable {
        PagePin(int page){if(pinnedPage!=-1)throw new IllegalStateException("NESTED_GRAPH_PIN");pinnedPage=page;data(page);}
        public void close(){int page=pinnedPage;pinnedPage=-1;trim(page);}
    }
    PagePin pinPage(int page){return new PagePin(page);}
    int type(int id){return pages.get(id/WIDTH).types[id%WIDTH];}
    /** Direct adjacency under a page pin; segmented arrays schedule their private chunks too. */
    @SuppressWarnings("unchecked") void localChildren(int id,java.util.function.Consumer<JsonNode> node,java.util.function.IntConsumer chunk){
        Object slot=data(id/WIDTH).slots[id%WIDTH];
        if(slot instanceof Segments a){for(int ref:a.chunks)chunk.accept(ref);}
        else if(slot instanceof Map<?,?> m){for(JsonNode child:((Map<String,JsonNode>)m).values())node.accept(child);}
        else for(JsonNode child:(List<JsonNode>)slot)node.accept(child);
    }
    JsonNode node(int id){if(closed)throw new IllegalStateException("GRAPH_STORE_CLOSED");if(id<0||id>=containers)throw new IllegalArgumentException("GRAPH_REFERENCE_BINDING");int type=pages.get(id/WIDTH).types[id%WIDTH];if(type!=1&&type!=2)throw new IllegalArgumentException("GRAPH_REFERENCE_BINDING");return reference(id,type);}
    final class Obj extends ObjectNode implements Stored {
        final int id;Obj(int id){super(factory,new Fields(id));this.id=id;}
        public int storeId(){return id;}public GraphSpill store(){return GraphSpill.this;}
    }
    final class Arr extends ArrayNode implements Stored {
        final int id;final Items values;
        Arr(int id){this(id,new Items(id));}
        private Arr(int id,Items values){super(factory,values);this.id=id;this.values=values;}
        public int storeId(){return id;}public GraphSpill store(){return GraphSpill.this;}
        @Override public Iterator<JsonNode> elements(){return values.iterator();}
        @Override public Iterator<JsonNode> values(){return values.iterator();}
    }
    final class Factory extends JsonNodeFactory {
        @Override public ObjectNode objectNode(){return (ObjectNode)allocate((byte)1);}
        @Override public ArrayNode arrayNode(){return (ArrayNode)allocate((byte)2);}
        @Override public ArrayNode arrayNode(int capacity){return arrayNode();}
    }
    GraphSpill(Path project,int cachePages,long diskCap)throws IOException {
        if(cachePages<1||diskCap<1)throw new IllegalArgumentException("GRAPH_SPILL_LIMIT");
        this.cachePages=cachePages;this.diskCap=diskCap;this.cacheByteCap=ResourceLimits.bytes("graph_cache_bytes",Math.min(128L<<20,Runtime.getRuntime().maxMemory()/8));
        // 1 keeps the historical project location; 2 uses private local temporary storage.
        boolean temporary=ResourceLimits.value("graph_location",1,2)==2;
        Path storage=temporary?Path.of(System.getProperty("java.io.tmpdir")).resolve("jsparser-r14-capacity"):project.resolve("jobs");
        if(temporary)Files.createDirectories(storage);
        directory=Files.createTempDirectory(storage,"r14-graph-");WorkerSession.privateDirectory(directory,temporary?null:project);
        file=directory.resolve("containers.bin");disk=new RandomAccessFile(file.toFile(),"rw");WorkProgress.store=this;
    }
    static GraphSpill configured(Path project)throws IOException {
        return System.getProperty("jsparser.resources.graph_cache_pages")==null?null:new GraphSpill(project,ResourceLimits.integer("graph_cache_pages",2048),ResourceLimits.bytes("graph_spill_bytes",32L<<30));
    }
    Scope activate(){return new Scope();}
    final class Scope implements AutoCloseable {
        final JsonNodeFactory previous=Json.MAPPER.getNodeFactory();Scope(){Json.MAPPER.setNodeFactory(factory);}
        public void close(){Json.MAPPER.setNodeFactory(previous);}
    }
    private void reap(){Ref r;while((r=(Ref)collected.poll())!=null)live.remove(r.id,r);}
    private JsonNode allocate(byte type) {return reference(allocateId(type),type);}
    private int allocateId(byte type) {
        if(containers==Integer.MAX_VALUE)throw new IllegalStateException("GRAPH_CONTAINER_INDEX_OVERFLOW");
        int id=containers++,page=id/WIDTH,slot=id%WIDTH;if(slot==0)pages.add(new Page());
        Data d=data(page);Page p=pages.get(page);p.types[slot]=type;p.count++;
        d.slots[slot]=type==1?new LinkedHashMap<String,JsonNode>():new ArrayList<JsonNode>();changed(id,0);
        return id;
    }
    private JsonNode reference(int id,int type) {
        if(id<0||id>=containers||pages.get(id/WIDTH).types[id%WIDTH]!=type)throw new IllegalArgumentException("GRAPH_REFERENCE_BINDING");
        reap();Ref old=live.get(id);JsonNode n=old==null?null:old.get();if(n!=null)return n;
        n=type==1?new Obj(id):new Arr(id);live.put(id,new Ref(id,n,collected));if(live.size()>LIVE_LIMIT){var it=live.entrySet().iterator();it.next();it.remove();}return n;
    }
    @SuppressWarnings("unchecked") private Map<String,JsonNode> fields(int id){return (Map<String,JsonNode>)data(id/WIDTH).slots[id%WIDTH];}
    @SuppressWarnings("unchecked") private List<JsonNode> items(int id){return (List<JsonNode>)data(id/WIDTH).slots[id%WIDTH];}
    private Object arrayData(int id){return data(id/WIDTH).slots[id%WIDTH];}
    private int arraySize(int id){Object a=arrayData(id);return a instanceof Segments x?x.size:((List<?>)a).size();}
    private JsonNode arrayGet(int id,int index){Object a=arrayData(id);int size=a instanceof Segments x?x.size:((List<?>)a).size();Objects.checkIndex(index,size);return a instanceof Segments x?items(x.chunks.get(index/CHUNK)).get(index%CHUNK):((List<JsonNode>)a).get(index);}
    private JsonNode arraySet(int id,int index,JsonNode value){Object a=arrayData(id);Objects.checkIndex(index,a instanceof Segments x?x.size:((List<?>)a).size());if(a instanceof Segments x)return arraySet(x.chunks.get(index/CHUNK),index%CHUNK,value);List<JsonNode> list=(List<JsonNode>)a;JsonNode old=list.get(index);if(sameValue(old,value)){skippedWrites++;return old;}long before=weight(list);list.set(index,value);changed(id,before);return old;}
    private void append(int id,JsonNode value){
        Object a=arrayData(id);
        if(a instanceof List<?> list&&list.size()<CHUNK){long before=weight(a);((List<JsonNode>)a).add(value);changed(id,before);return;}
        if(a instanceof List<?>){List<JsonNode> first=new ArrayList<>((List<JsonNode>)a);int chunk=allocateId((byte)3);Data d=data(chunk/WIDTH);long before=weight(d.slots[chunk%WIDTH]);d.slots[chunk%WIDTH]=first;changed(chunk,before);Segments x=new Segments();x.size=first.size();x.chunks.add(chunk);d=data(id/WIDTH);before=weight(d.slots[id%WIDTH]);d.slots[id%WIDTH]=x;changed(id,before);a=x;}
        Segments x=(Segments)a;int chunk;
        boolean newChunk=x.size%CHUNK==0;
        if(newChunk){chunk=allocateId((byte)3);}else chunk=x.chunks.get(x.chunks.size()-1);
        List<JsonNode> list=items(chunk);long before=weight(list);list.add(value);changed(chunk,before);
        x=(Segments)arrayData(id);before=weight(x);if(newChunk)x.chunks.add(chunk);x.size++;changed(id,before);
    }
    private JsonNode removeLast(int id){Object a=arrayData(id);if(a instanceof Segments x){int chunk=x.chunks.get(x.chunks.size()-1);List<JsonNode> list=items(chunk);long before=weight(list);JsonNode old=list.remove(list.size()-1);boolean empty=list.isEmpty();changed(chunk,before);x=(Segments)arrayData(id);before=weight(x);x.size--;if(empty)x.chunks.remove(x.chunks.size()-1);changed(id,before);return old;}List<JsonNode> list=(List<JsonNode>)a;long before=weight(list);JsonNode old=list.remove(list.size()-1);changed(id,before);return old;}
    private void dirty(int id){data(id/WIDTH).dirty=true;}
    private Data data(int id) {
        if(closed)throw new IllegalStateException("GRAPH_STORE_CLOSED");
        Data d=cache.get(id);if(d!=null){cacheHits++;return d;}
        try {
            Page p=pages.get(id);d=p.offset<0?new Data():load(id,p);cache.put(id,d);residentBytes+=d.weight;peakResidentBytes=Math.max(peakResidentBytes,residentBytes);trim(id);
            return d;
        }catch(IOException e){throw new UncheckedIOException(e);}
    }
    private Data load(int id,Page p)throws IOException {
        if(p.offset<0||p.length<1||p.offset>disk.length()-p.length)throw new IOException("GRAPH_PAGE_TRUNCATED");
        byte[] raw=new byte[p.length];long ioStarted=System.nanoTime();
        try{disk.seek(p.offset);disk.readFully(raw);}finally{readIoNanos+=System.nanoTime()-ioStarted;}
        read+=raw.length;loads++;
        if(!MessageDigest.isEqual(org.jsparser.common.Hashing.digest().digest(raw),p.digest))throw new IOException("GRAPH_PAGE_HASH");
        try(var in=new DataInputStream(new ByteArrayInputStream(raw))){
            if(in.readInt()!=MAGIC||in.readInt()!=id||in.readInt()!=p.count)throw new IOException("GRAPH_PAGE_BINDING");Data d=new Data();
            for(int slot=0;slot<p.count;slot++) {
                int type=in.readUnsignedByte(),count=in.readInt();if(type!=p.types[slot]||count < -1||count>raw.length)throw new IOException("GRAPH_CONTAINER_FRAMING");
                if(type==2&&count==-1){Segments x=new Segments();x.size=in.readInt();int chunks=in.readInt();if(x.size<0||chunks!=(x.size+CHUNK-1)/CHUNK||chunks>raw.length/4)throw new IOException("GRAPH_SEGMENT_FRAMING");for(int i=0;i<chunks;i++){int ref=in.readInt();if(ref<0||ref>=containers||pages.get(ref/WIDTH).types[ref%WIDTH]!=3)throw new IOException("GRAPH_SEGMENT_REFERENCE");x.chunks.add(ref);}d.slots[slot]=x;}
                else if(count<0)throw new IOException("GRAPH_CONTAINER_FRAMING");
                else if(type==1){Map<String,JsonNode> map=new LinkedHashMap<>();for(int i=0;i<count;i++){String key=string(in,raw.length);JsonNode value=value(in,raw.length);if(map.putIfAbsent(key,value)!=null)throw new IOException("GRAPH_DUPLICATE_KEY");}d.slots[slot]=map;}
                else {List<JsonNode> list=new ArrayList<>(count);for(int i=0;i<count;i++)list.add(value(in,raw.length));d.slots[slot]=list;}
            }
            if(in.read()!=-1)throw new IOException("GRAPH_PAGE_TRAILING");for(Object slot:d.slots)d.weight+=weight(slot);return d;
        }
    }
    private void save(int id,Data d)throws IOException {
        if(!d.dirty)return;Page p=pages.get(id);ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(var out=new DataOutputStream(bytes)){
            out.writeInt(MAGIC);out.writeInt(id);out.writeInt(p.count);
            for(int slot=0;slot<p.count;slot++) {
                int type=p.types[slot];out.writeByte(type);
                if(type==1){@SuppressWarnings("unchecked") Map<String,JsonNode> map=(Map<String,JsonNode>)d.slots[slot];out.writeInt(map.size());for(var e:map.entrySet()){string(out,e.getKey());value(out,e.getValue());}}
                else if(d.slots[slot] instanceof Segments x){out.writeInt(-1);out.writeInt(x.size);out.writeInt(x.chunks.size());for(int chunk:x.chunks)out.writeInt(chunk);}
                else {@SuppressWarnings("unchecked") List<JsonNode> list=(List<JsonNode>)d.slots[slot];out.writeInt(list.size());for(JsonNode n:list)value(out,n);}
            }
        }
        byte[] raw=bytes.toByteArray();maxPageBytes=Math.max(maxPageBytes,raw.length);long offset=disk.length();
        if(raw.length>diskCap-offset)throw new IOException("GRAPH_SPILL_DISK_CAP");
        if((evictions&255)==0&&Files.getFileStore(directory).getUsableSpace()<(256L<<20))throw new IOException("GRAPH_SPILL_DISK_PRESSURE");
        long ioStarted=System.nanoTime();try{disk.seek(offset);disk.write(raw);}finally{writeIoNanos+=System.nanoTime()-ioStarted;}
        p.offset=offset;p.length=raw.length;p.digest=org.jsparser.common.Hashing.digest().digest(raw);d.dirty=false;written+=raw.length;
    }
    private static void string(DataOutputStream out,String value)throws IOException {
        for(int i=0;i<value.length();i++){char c=value.charAt(i);if(Character.isHighSurrogate(c)){if(++i>=value.length()||!Character.isLowSurrogate(value.charAt(i)))throw new IOException("GRAPH_INVALID_SCALAR");}else if(Character.isLowSurrogate(c))throw new IOException("GRAPH_INVALID_SCALAR");}
        byte[] b=value.getBytes(StandardCharsets.UTF_8);out.writeInt(b.length);out.write(b);
    }
    private static String string(DataInputStream in,int bound)throws IOException {int length=in.readInt();if(length<0||length>bound||length>in.available())throw new IOException("GRAPH_STRING_LENGTH");byte[] b=in.readNBytes(length);return StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(b)).toString();}
    private void value(DataOutputStream out,JsonNode n)throws IOException {
        if(n instanceof Stored s&&s.store()==this){out.writeByte(n.isObject()?12:13);out.writeInt(s.storeId());}
        else if(n.isContainerNode()) {out.writeByte(14);Integer id=externalIds.get(n);if(id==null){id=external.size();externalIds.put(n,id);external.add(n);}out.writeInt(id);}
        else if(n.isTextual()){out.writeByte(1);string(out,n.textValue());}
        else if(n.isBoolean()){out.writeByte(n.booleanValue()?2:3);}
        else if(n.isNull())out.writeByte(0);
        else if(n.isInt()){out.writeByte(4);out.writeInt(n.intValue());}
        else if(n.isLong()){out.writeByte(5);out.writeLong(n.longValue());}
        else if(n.isBigInteger()){out.writeByte(6);string(out,n.bigIntegerValue().toString());}
        else if(n.isBigDecimal()){out.writeByte(7);string(out,n.decimalValue().toString());}
        else if(n.isFloat()){out.writeByte(8);out.writeFloat(n.floatValue());}
        else if(n.isDouble()){out.writeByte(9);out.writeDouble(n.doubleValue());}
        else if(n.isMissingNode())out.writeByte(10);
        else throw new IOException("GRAPH_UNSUPPORTED_NODE:"+n.getNodeType());
    }
    private JsonNode value(DataInputStream in,int bound)throws IOException {
        return switch(in.readUnsignedByte()) {
            case 0->NullNode.instance;case 1->TextNode.valueOf(string(in,bound));case 2->BooleanNode.TRUE;case 3->BooleanNode.FALSE;
            case 4->IntNode.valueOf(in.readInt());case 5->LongNode.valueOf(in.readLong());case 6->BigIntegerNode.valueOf(new java.math.BigInteger(string(in,bound)));
            case 7->DecimalNode.valueOf(new java.math.BigDecimal(string(in,bound)));case 8->FloatNode.valueOf(in.readFloat());case 9->DoubleNode.valueOf(in.readDouble());case 10->MissingNode.getInstance();
            case 12->reference(in.readInt(),1);case 13->reference(in.readInt(),2);
            case 14->{int id=in.readInt();if(id<0||id>=external.size())throw new IOException("GRAPH_EXTERNAL_REFERENCE");yield external.get(id);}
            default->throw new IOException("GRAPH_VALUE_TAG");
        };
    }
    final class Fields extends AbstractMap<String,JsonNode> {
        final int id;Fields(int id){this.id=id;}
        public int size(){return fields(id).size();}public JsonNode get(Object key){return fields(id).get(key);}
        public boolean containsKey(Object key){return fields(id).containsKey(key);}
        public JsonNode put(String key,JsonNode value){Objects.requireNonNull(key);Objects.requireNonNull(value);Map<String,JsonNode> map=fields(id);JsonNode old=map.get(key);if(sameValue(old,value)){skippedWrites++;return old;}long before=weight(map);map.put(key,value);changed(id,before);return old;}
        public JsonNode remove(Object key){Map<String,JsonNode> map=fields(id);if(!map.containsKey(key)){skippedWrites++;return null;}long before=weight(map);JsonNode old=map.remove(key);changed(id,before);return old;}public void clear(){Map<String,JsonNode> map=fields(id);if(map.isEmpty()){skippedWrites++;return;}long before=weight(map);map.clear();changed(id,before);}
        public Set<Entry<String,JsonNode>> entrySet(){return new AbstractSet<>(){
            public int size(){return Fields.this.size();}
            public Iterator<Entry<String,JsonNode>> iterator(){String[] keys=fields(id).keySet().toArray(String[]::new);return new Iterator<>(){
                int index;String last;public boolean hasNext(){return index<keys.length;}
                public Entry<String,JsonNode> next(){if(!hasNext())throw new NoSuchElementException();last=keys[index++];final String key=last;return new SimpleEntry<>(key,Fields.this.get(key)){public JsonNode setValue(JsonNode n){JsonNode old=Fields.this.put(key,n);super.setValue(n);return old;}};}
                public void remove(){if(last==null)throw new IllegalStateException();Fields.this.remove(last);last=null;}
            };}
        };}
    }
    final class Items extends AbstractList<JsonNode> {
        final int id;Items(int id){this.id=id;}
        public int size(){return arraySize(id);}public JsonNode get(int index){return arrayGet(id,index);}
        // A bounded cursor holds at most one chunk of handles, not the whole parent.
        // Any store mutation invalidates the snapshot, including mutations via recreated wrappers.
        @Override public Iterator<JsonNode> iterator(){return new Iterator<>(){
            int index,start=-1;long version=-1;JsonNode[] chunk=new JsonNode[0];int count;boolean removable;
            private void refresh(){if(version==mutationVersion)return;count=arraySize(id);version=mutationVersion;start=-1;}
            public boolean hasNext(){refresh();return index<count;}
            public JsonNode next(){if(!hasNext())throw new NoSuchElementException();if(start<0||index>=start+chunk.length){start=index;int end=Math.min(count,index+CHUNK);chunk=new JsonNode[end-index];for(int i=index;i<end;i++)chunk[i-index]=arrayGet(id,i);}removable=true;return chunk[index++-start];}
            public void remove(){if(!removable)throw new IllegalStateException();Items.this.remove(--index);version=-1;removable=false;}
        };}
        public JsonNode set(int index,JsonNode value){return arraySet(id,index,Objects.requireNonNull(value));}
        public void add(int index,JsonNode value){Objects.requireNonNull(value);int size=size();if(index<0||index>size)throw new IndexOutOfBoundsException(index);append(id,value);for(int i=size;i>index;i--)arraySet(id,i,arrayGet(id,i-1));if(index<size)arraySet(id,index,value);modCount++;}
        public JsonNode remove(int index){JsonNode old=get(index);int size=size();for(int i=index;i<size-1;i++)arraySet(id,i,arrayGet(id,i+1));GraphSpill.this.removeLast(id);modCount++;return old;}
        public void clear(){Object a=arrayData(id);if(size()==0){skippedWrites++;return;}Data d=data(id/WIDTH);long before=weight(d.slots[id%WIDTH]);d.slots[id%WIDTH]=new ArrayList<JsonNode>();changed(id,before);modCount++;}
    }
    final class Copier {
        final IdentityHashMap<JsonNode,JsonNode> seen=new IdentityHashMap<>();
        JsonNode copy(JsonNode n) {
            if(!n.isContainerNode()||n instanceof Stored s&&s.store()==GraphSpill.this)return n;
            JsonNode old=seen.get(n);if(old!=null)return old;
            if(n.isObject()){ObjectNode result=factory.objectNode();seen.put(n,result);n.properties().forEach(e->result.set(e.getKey(),copy(e.getValue())));return result;}
            ArrayNode result=factory.arrayNode();seen.put(n,result);for(JsonNode child:n)result.add(copy(child));return result;
        }
    }
    CandidateClosure.Closed stage(ProjectionDecoder p,CandidateClosure.Closed closure) {
        Copier copier=new Copier();for(var e:p.values.entrySet())e.setValue((ObjectNode)copier.copy(e.getValue()));
        return new CandidateClosure.Closed((ArrayNode)copier.copy(closure.candidates()),(ArrayNode)copier.copy(closure.events()),closure.explicitlyDropped());
    }
    void flushAndEvict()throws IOException {for(var e:cache.entrySet())save(e.getKey(),e.getValue());cache.clear();residentBytes=0;mutationVersion++;}
    ObjectNode metrics(){return memoryObject("phase","private_graph_spill","path",directory.toString(),"containers",containers,"cache_pages",cachePages,"page_containers",WIDTH,"pages",pages.size(),"bytes_written",written,"bytes_read",read,"page_loads",loads,"evictions",evictions,"external_containers",external.size(),"disk_cap_bytes",diskCap,"restart_point",false,"cache_byte_cap",cacheByteCap,"resident_bytes_estimate",residentBytes,"peak_resident_bytes_estimate",peakResidentBytes,"max_serialized_page_bytes",maxPageBytes,"cache_hits",cacheHits,"skipped_noop_writes",skippedWrites,"array_chunk_entries",CHUNK,"read_io_nanos",readIoNanos,"write_io_nanos",writeIoNanos);}
    private static ObjectNode memoryObject(Object... values){ObjectNode out=JsonNodeFactory.instance.objectNode();for(int i=0;i<values.length;i+=2)out.set((String)values[i],Json.node(values[i+1]));return out;}
    void snapshot()throws IOException {Files.writeString(directory.resolve("metrics.json"),Json.canonical(metrics()));}
    public void close()throws IOException {if(!closed){flushAndEvict();closed=true;disk.close();if(WorkProgress.store==this)WorkProgress.store=null;}}
}
