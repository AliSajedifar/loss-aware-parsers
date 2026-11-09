package org.mono2micro.parser.extraction;

import java.util.List;
import org.mono2micro.parser.contract.resolution.SymbolReference;

public sealed interface NormalizedAnnotationValueDraft permits NormalizedAnnotationValueDraft.Literal,
        NormalizedAnnotationValueDraft.EnumConstant, NormalizedAnnotationValueDraft.ClassLiteral,
        NormalizedAnnotationValueDraft.Array, NormalizedAnnotationValueDraft.NestedAnnotation,
        NormalizedAnnotationValueDraft.Constant {
    record Literal(String literalKind, String canonicalValue) implements NormalizedAnnotationValueDraft { }
    record EnumConstant(SymbolReference enumType, String constantName) implements NormalizedAnnotationValueDraft { }
    record ClassLiteral(SymbolReference typeReference) implements NormalizedAnnotationValueDraft { }
    record Array(List<NormalizedAnnotationValueDraft> elements) implements NormalizedAnnotationValueDraft {
        public Array { elements = List.copyOf(elements); }
    }
    record NestedAnnotation(SymbolReference annotationType, List<AnnotationValueDraft> memberValues)
            implements NormalizedAnnotationValueDraft {
        public NestedAnnotation { memberValues = List.copyOf(memberValues); }
    }
    record Constant(SymbolReference constantReference, NormalizedAnnotationValueDraft value)
            implements NormalizedAnnotationValueDraft { }
}
