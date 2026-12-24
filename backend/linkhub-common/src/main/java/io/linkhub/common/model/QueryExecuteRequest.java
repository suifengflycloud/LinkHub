package io.linkhub.common.model;

import jakarta.validation.constraints.NotBlank;

public record QueryExecuteRequest(
        @NotBlank String connectionId,
        String database,
        String schema,
        @NotBlank String sql,
        Integer maxRows,
        Integer offset,
        boolean maskSensitiveData,
        boolean confirmedHighRisk,
        String executionId
) {
    public int effectiveMaxRows() {
        if (maxRows == null || maxRows <= 0) {
            return 1000;
        }
        return Math.min(maxRows, 100_000);
    }
}
