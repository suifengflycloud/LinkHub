package io.linkhub.common.model;

import java.util.List;

public record QueryResult(
        String executionId,
        String statementType,
        List<ColumnInfo> columns,
        List<List<Object>> rows,
        long affectedRows,
        boolean hasMoreRows,
        boolean masked,
        long executionTimeMs,
        long fetchTimeMs,
        SqlSafetyReport safetyReport,
        String message
) {
    public record ColumnInfo(
            String name,
            String label,
            String typeName,
            int jdbcType,
            boolean nullable,
            boolean primaryKey,
            boolean masked
    ) {}
}
