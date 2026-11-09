package org.mono2micro.parser.validation.harness;

record RunSymbol(String id, String rootId, BuildUnitParticipation participation,
                 String declarationDescriptor, String declaringTypeId,
                 String declaringTypeDescriptor) { }
