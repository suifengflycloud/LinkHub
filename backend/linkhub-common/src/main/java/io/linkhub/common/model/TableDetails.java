package io.linkhub.common.model;

import java.util.List;

public record TableDetails(
        String database,
        String schema,
        String tableName,
        String tableType,
        String comment,
        Long estimatedRows,
        List<ColumnSchema> columns,
        List<IndexSchema> indexes,
        List<ForeignKeySchema> foreignKeys,
        String ddl
) {
    public record ColumnSchema(
            String name,
            String typeName,
            int size,
            int decimalDigits,
            boolean nullable,
            boolean primaryKey,
            boolean autoIncrement,
            String defaultValue,
            String comment
    ) {}

    public record IndexSchema(
            String name,
            boolean unique,
            List<String> columns,
            String type
    ) {}

    public record ForeignKeySchema(
            String name,
            String columnName,
            String referencedTable,
            String referencedColumn,
            String updateRule,
            String deleteRule
    ) {}
}
