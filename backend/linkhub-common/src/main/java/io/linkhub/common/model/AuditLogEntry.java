package io.linkhub.common.model;

import io.linkhub.common.enums.SqlRiskLevel;
import java.time.Instant;

public record AuditLogEntry(
        long id,
        String action,
        String connectionId,
        String connectionName,
        String environment,
        SqlRiskLevel riskLevel,
        String summary,
        String detail,
        boolean success,
        long durationMs,
        String prevHash,
        String entryHash,
        Instant createdAt
) {}
