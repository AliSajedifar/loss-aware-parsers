package org.mono2micro.parser.frontend;

@FunctionalInterface
public interface ParsedUnitAction<T> {
    T apply(ParsedUnit unit, SemanticResolver resolver);
}
