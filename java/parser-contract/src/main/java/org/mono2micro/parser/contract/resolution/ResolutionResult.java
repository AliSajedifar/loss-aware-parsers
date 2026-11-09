package org.mono2micro.parser.contract.resolution;

import java.util.List;
import java.util.Objects;

public record ResolutionResult<T>(
        boolean requested,
        boolean attempted,
        ResolutionStatus status,
        T target,
        List<T> candidates,
        String descriptor,
        String causeCode,
        List<String> diagnosticIds,
        T declaringTypeReference,
        T receiverTypeReference,
        String nativeEvidenceReference) {

    public ResolutionResult(boolean requested, boolean attempted, ResolutionStatus status, T target,
                            List<T> candidates, String descriptor, String causeCode,
                            List<String> diagnosticIds) {
        this(requested, attempted, status, target, candidates, descriptor, causeCode, diagnosticIds,
                null, null, null);
    }

    public ResolutionResult {
        Objects.requireNonNull(status, "status");
        candidates = List.copyOf(Objects.requireNonNull(candidates, "candidates"));
        diagnosticIds = List.copyOf(Objects.requireNonNull(diagnosticIds, "diagnosticIds"));
        validate(requested, attempted, status, target, candidates, descriptor, causeCode, diagnosticIds);
    }

    public static <T> ResolutionResult<T> resolved(ResolutionStatus status, T target, String descriptor) {
        return new ResolutionResult<>(true, true, status, Objects.requireNonNull(target), List.of(),
                descriptor, null, List.of(), null, null, null);
    }

    public static <T> ResolutionResult<T> unresolved(String descriptor, String causeCode) {
        return new ResolutionResult<>(true, true, ResolutionStatus.UNRESOLVED, null, List.of(),
                descriptor, causeCode, List.of(), null, null, null);
    }

    public static <T> ResolutionResult<T> notAttempted(String causeCode) {
        return new ResolutionResult<>(false, false, ResolutionStatus.NOT_ATTEMPTED, null, List.of(),
                null, causeCode, List.of(), null, null, null);
    }

    public ResolutionResult<T> withTypeEvidence(T declaringType, T receiverType, String evidenceReference) {
        return new ResolutionResult<>(requested, attempted, status, target, candidates, descriptor, causeCode,
                diagnosticIds, declaringType, receiverType, evidenceReference);
    }

    public ResolutionResult<T> withDiagnosticIds(List<String> ids) {
        return new ResolutionResult<>(requested, attempted, status, target, candidates, descriptor, causeCode,
                ids, declaringTypeReference, receiverTypeReference, nativeEvidenceReference);
    }

    private static void validate(boolean requested, boolean attempted, ResolutionStatus status, Object target,
                                 List<?> candidates, String descriptor, String causeCode, List<String> diagnostics) {
        switch (status) {
            case RESOLVED_LOCAL, RESOLVED_PROJECT_EXCLUDED, RESOLVED_EXTERNAL -> {
                if (target == null || !candidates.isEmpty() || !requested || !attempted) {
                    throw new IllegalArgumentException(status + " requires exactly one target and an attempted request");
                }
            }
            case RECOVERED_PARTIAL -> {
                if (!requested || !attempted || candidates.size() > 1 || isBlank(causeCode)) {
                    throw new IllegalArgumentException("RECOVERED_PARTIAL requires attempted evidence and a cause");
                }
            }
            case AMBIGUOUS -> {
                if (target != null || !requested || !attempted
                        || (candidates.size() < 2 && !"UNENUMERATED_AMBIGUITY".equals(causeCode))) {
                    throw new IllegalArgumentException("AMBIGUOUS requires candidates or an explicit unenumerated cause");
                }
            }
            case UNRESOLVED -> {
                if (target != null || !candidates.isEmpty() || !requested || !attempted || isBlank(causeCode)) {
                    throw new IllegalArgumentException("UNRESOLVED requires an attempted request and cause");
                }
            }
            case NOT_ATTEMPTED -> {
                if (target != null || !candidates.isEmpty() || attempted || isBlank(causeCode)) {
                    throw new IllegalArgumentException("NOT_ATTEMPTED requires no target and a policy cause");
                }
            }
            case NOT_APPLICABLE, EXCLUDED -> {
                if (target != null || !candidates.isEmpty() || isBlank(causeCode)) {
                    throw new IllegalArgumentException(status + " requires no target and an explicit cause");
                }
            }
            case FAILED -> {
                if (target != null || !candidates.isEmpty() || isBlank(causeCode) || diagnostics.isEmpty()) {
                    throw new IllegalArgumentException("FAILED requires a cause and diagnostic");
                }
            }
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
