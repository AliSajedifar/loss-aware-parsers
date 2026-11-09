package org.mono2micro.parser.representation;

import java.util.List;
import org.mono2micro.parser.contract.resolution.ResolutionResult;
import org.mono2micro.parser.contract.resolution.SymbolReference;
import org.mono2micro.parser.source.SourceSpan;

public record InvocationSiteRecord(String id, String semanticKey, String callerId, String fileId,
                                   String kind, String lexicalName, String lexicalDescriptor, SourceSpan span,
                                   String exactSourceSlice, String receiverSourceSlice, int argumentCount,
                                   SymbolReference receiverStaticTypeReference,
                                   ResolutionResult<SymbolReference> declaredTarget,
                                   List<String> requirementRefs)
        implements Comparable<InvocationSiteRecord> {
    public InvocationSiteRecord {
        if (id == null || semanticKey == null || callerId == null || fileId == null || kind == null
                || lexicalName == null || lexicalDescriptor == null || span == null
                || exactSourceSlice == null || declaredTarget == null)
            throw new IllegalArgumentException("Invocation fields are required");
        if (argumentCount < 0) throw new IllegalArgumentException("argumentCount must be non-negative");
        if (!java.util.Objects.equals(receiverStaticTypeReference, declaredTarget.receiverTypeReference()))
            throw new IllegalArgumentException("Receiver static type must agree with resolution evidence");
        requirementRefs = requirementRefs.stream().distinct().sorted().toList();
    }
    @Override public int compareTo(InvocationSiteRecord other) {
        int c = fileId.compareTo(other.fileId);
        if (c != 0) return c;
        c = Long.compare(span.startUtf8Byte(), other.span.startUtf8Byte());
        if (c != 0) return c;
        c = Long.compare(span.endUtf8Byte(), other.span.endUtf8Byte());
        return c != 0 ? c : id.compareTo(other.id);
    }
}
