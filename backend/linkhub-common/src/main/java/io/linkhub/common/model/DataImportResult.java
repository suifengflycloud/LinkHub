package io.linkhub.common.model;

import java.util.List;

public record DataImportResult(
        String tableName,
        int totalRowsParsed,
        int insertedRows,
        long durationMs,
        List<String> columnsMapped
) {}
