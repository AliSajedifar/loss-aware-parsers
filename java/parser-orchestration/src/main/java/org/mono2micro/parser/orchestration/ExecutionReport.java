package org.mono2micro.parser.orchestration;

import java.time.Instant;

public record ExecutionReport(String executionId, Instant startedAt, Instant completedAt,
                              String frontendId, String resultHash) { }
