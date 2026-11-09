package org.mono2micro.parser.extraction;

import org.mono2micro.parser.source.SourceSpan;

public record LexicalDraft(long targetToken, String role, SourceSpan span) { }
