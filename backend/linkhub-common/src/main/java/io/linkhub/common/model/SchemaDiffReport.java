package io.linkhub.common.model;

import java.util.List;

public record SchemaDiffReport(
        String sourceLabel,
        String targetLabel,
        DiffSummary summary,
        List<TableDiff> tableDiffs,
        String migrationSql
) {
    public record DiffSummary(
            int addedTables,
            int removedTables,
            int modifiedTables,
            int identicalTables
    ) {}

    public record TableDiff(
            String tableName,
            String status, // ADDED, REMOVED, MODIFIED, IDENTICAL
            List<ColumnDiff> columnDiffs,
            List<String> indexChanges,
            String suggestedSql
    ) {}

    public record ColumnDiff(
            String columnName,
            String status, // ADDED, REMOVED, MODIFIED
            String sourceSpec,
            String targetSpec
    ) {}
}
