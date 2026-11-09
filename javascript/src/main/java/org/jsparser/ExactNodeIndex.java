package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Invocation-scoped exact lookup. Full keys, primitive entries, temporary node materialization.
 * Map is a read-compatible adapter for existing validators; no String/node entry objects retained.
 * Rebuild after structural/key mutations; other field edits remain visible through handles.
 */
final class ExactNodeIndex extends AbstractMap<String,JsonNode> implements AutoCloseable {
    private static final int BLOCK=4096, BYTES=65536;
    private final List<byte[]> keys=new ArrayList<>();
    private final List<int[]> offsets=new ArrayList<>(),lengths=new ArrayList<>(),hashes=new ArrayList<>();
    private final NodeHandles nodes=new NodeHandles();
    private int[] table=new int[16];
    private int used;private boolean closed;
    private void open(){if(closed)throw new IllegalStateException("INDEX_CLOSED");}
    // Lowercase SHA-256 suffixes are losslessly packed, including the entire kind/prefix.
    static byte[] encode(String id){
        int split=id.length()-64;boolean hex=split>0&&id.charAt(split-1)==':';
        for(int i=Math.max(0,split);hex&&i<id.length();i++)hex=id.charAt(i)>='0'&&id.charAt(i)<='9'||id.charAt(i)>='a'&&id.charAt(i)<='f';
        byte[] text=(hex?id.substring(0,split):id).getBytes(StandardCharsets.UTF_8),out=new byte[text.length+1+(hex?32:0)];out[0]=(byte)(hex?1:0);System.arraycopy(text,0,out,1,text.length);
        if(hex)for(int i=0;i<32;i++)out[text.length+1+i]=(byte)((Character.digit(id.charAt(split+2*i),16)<<4)|Character.digit(id.charAt(split+2*i+1),16));return out;
    }
    private int value(List<int[]> blocks,int i){return blocks.get(i/BLOCK)[i%BLOCK];}
    private byte keyByte(int offset){return keys.get(offset/BYTES)[offset%BYTES];}
    private boolean equal(int i,byte[] key){if(value(lengths,i)!=key.length)return false;int offset=value(offsets,i);for(int j=0;j<key.length;j++)if(keyByte(offset+j)!=key[j])return false;return true;}
    private int slot(byte[] key,int hash){int slot=(hash^(hash>>>16))&(table.length-1);while(table[slot]!=0&&!equal(table[slot]-1,key))slot=(slot+1)&(table.length-1);return slot;}
    int ordinal(String key){open();byte[] bytes=encode(key);return table[slot(bytes,Arrays.hashCode(bytes))]-1;}
    public int size(){open();return nodes.size();}
    public JsonNode get(Object key){if(!(key instanceof String s))return null;int i=ordinal(s);return i<0?null:nodes.get(i);}
    public boolean containsKey(Object key){return key instanceof String s&&ordinal(s)>=0;}
    public JsonNode put(String key,JsonNode node){
        open();Objects.requireNonNull(node);byte[] encoded=encode(key);int hash=Arrays.hashCode(encoded),slot=slot(encoded,hash);
        if(table[slot]!=0)return nodes.set(table[slot]-1,node);
        if((size()+1L)*10>table.length*6L){
            if(table.length>=1<<29)throw new IllegalStateException("INDEX_ENTRY_CAPACITY");table=new int[table.length*2];
            for(int i=0;i<size();i++){int h=value(hashes,i),p=(h^(h>>>16))&(table.length-1);while(table[p]!=0)p=(p+1)&(table.length-1);table[p]=i+1;}slot=slot(encoded,hash);
        }
        if(encoded.length>Integer.MAX_VALUE-used)throw new IllegalStateException("INDEX_KEY_CAPACITY");int index=size();
        if(index%BLOCK==0){offsets.add(new int[16]);lengths.add(new int[16]);hashes.add(new int[16]);}
        int block=index/BLOCK,entry=index%BLOCK;if(entry==offsets.get(block).length)for(List<int[]> blocks:List.of(offsets,lengths,hashes))blocks.set(block,Arrays.copyOf(blocks.get(block),Math.min(BLOCK,entry*2)));
        offsets.get(index/BLOCK)[index%BLOCK]=used;lengths.get(index/BLOCK)[index%BLOCK]=encoded.length;hashes.get(index/BLOCK)[index%BLOCK]=hash;
        for(byte b:encoded){if(used%BYTES==0)keys.add(new byte[256]);int page=used/BYTES,position=used%BYTES;if(position==keys.get(page).length)keys.set(page,Arrays.copyOf(keys.get(page),Math.min(BYTES,position*2)));keys.get(page)[position]=b;used++;}
        nodes.add(node);table[slot]=index+1;return null;
    }
    JsonNode nodeAt(int i){open();return nodes.get(i);}
    int compareKeys(int a,int b){
        if(a==b)return 0;int ao=value(offsets,a),bo=value(offsets,b),al=value(lengths,a),bl=value(lengths,b),type=keyByte(ao);
        if(type==keyByte(bo)){
            int ap=al-(type==1?32:0),bp=bl-(type==1?32:0);
            // ASCII prefixes and fixed-length hexadecimal tails preserve String ordering.
            if(type==0||ap==bp){boolean ascii=true;for(int i=1;i<ap;i++)if(keyByte(ao+i)<0)ascii=false;for(int i=1;i<bp;i++)if(keyByte(bo+i)<0)ascii=false;
                if(ascii){for(int i=1;i<Math.min(al,bl);i++){int d=(keyByte(ao+i)&255)-(keyByte(bo+i)&255);if(d!=0)return d;}return Integer.compare(al,bl);}
            }
        }
        return keyAt(a).compareTo(keyAt(b));
    }
    String keyAt(int i){open();Objects.checkIndex(i,size());int offset=value(offsets,i),length=value(lengths,i);byte[] bytes=new byte[length];for(int j=0;j<length;j++)bytes[j]=keyByte(offset+j);
        return bytes[0]==0?new String(bytes,1,length-1,StandardCharsets.UTF_8):new String(bytes,1,length-33,StandardCharsets.UTF_8)+HexFormat.of().formatHex(bytes,length-32,length);
    }
    public Collection<JsonNode> values(){open();return Collections.unmodifiableList(nodes);}
    void addKey(String key){put(key,com.fasterxml.jackson.databind.node.BooleanNode.TRUE);}
    int[] sortedOrdinals(){int n=size();int[] order=new int[n],scratch=new int[n];for(int i=0;i<n;i++)order[i]=i;
        for(long width=1;width<n;width*=2)for(long start=0;start<n;start+=2*width){int lo=(int)start,mid=(int)Math.min(start+width,n),hi=(int)Math.min(start+2*width,n),x=lo,y=mid;
            for(int k=lo;k<hi;k++)scratch[k]=y>=hi||x<mid&&compareKeys(order[x],order[y])<=0?order[x++]:order[y++];System.arraycopy(scratch,lo,order,lo,hi-lo);
        }return order;
    }
    boolean matchesSortedKeys(JsonNode values,int[] order){if(values.size()!=size())return false;int i=0;for(JsonNode value:values)if(!value.isTextual()||!value.asText().equals(keyAt(order[i++])))return false;return true;}
    boolean matchesSortedKeys(JsonNode values){return matchesSortedKeys(values,sortedOrdinals());}
    public Set<Entry<String,JsonNode>> entrySet(){open();return new AbstractSet<>(){
        public int size(){return ExactNodeIndex.this.size();}
        public Iterator<Entry<String,JsonNode>> iterator(){return new Iterator<>(){int i;public boolean hasNext(){return i<size();}public Entry<String,JsonNode> next(){if(!hasNext())throw new NoSuchElementException();int row=i++;return new SimpleImmutableEntry<>(keyAt(row),nodeAt(row));}};}
    };}
    ObjectNode metrics(){open();long entries=0,bytes=0;for(int[] block:offsets)entries+=block.length;for(byte[] block:keys)bytes+=block.length;
        // Operational counters must not allocate containers in the active graph factory.
        ObjectNode out=com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        out.put("entries",size()).put("table_capacity",table.length).put("entry_capacity",entries).put("packed_key_bytes",used).put("key_capacity_bytes",bytes)
            .put("handle_capacity_bytes",nodes.capacityBytes()).put("primitive_capacity_bytes",table.length*4L+entries*12+nodes.capacityBytes()+bytes)
            .put("ordinary_node_roots",nodes.ordinaryRoots()).put("stored_wrapper_roots",0);return out;}
    public void close(){nodes.close();keys.clear();offsets.clear();lengths.clear();hashes.clear();table=new int[0];used=0;closed=true;}
    static ExactNodeIndex rows(JsonNode rows,String field){ExactNodeIndex index=new ExactNodeIndex();try{for(JsonNode n:rows){String key=n.path(field).asText();if(index.put(key,n)!=null)throw new IllegalArgumentException("DUPLICATE_PUBLIC_ID:"+key);WorkProgress.unit();}return index;}catch(RuntimeException e){index.close();throw e;}}
}
