package io.linkhub.common.model;

import java.time.Instant;

public record QueryHistoryEntry(
        long id,
        String connectionId,
        String connectionName,
        String databaseName,
        String sqlText,
        String statementType,
        boolean success,
        long rowCount,
        long executionTimeMs,
        String errorMessage,
        Instant executedAt
) {}
