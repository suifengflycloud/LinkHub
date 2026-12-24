package io.linkhub.common.model;

import java.util.List;

public record ErDiagramModel(
        String connectionId,
        String database,
        String schema,
        List<ErTableNode> tables,
        List<ErRelationEdge> relationships
) {
    public record ErTableNode(
            String id,
            String tableName,
            String tableType,
            Long estimatedRows,
            double x,
            double y,
            List<TableDetails.ColumnSchema> columns
    ) {}

    public record ErRelationEdge(
            String id,
            String sourceTable,
            String sourceColumn,
            String targetTable,
            String targetColumn,
            String constraintName
    ) {}
}
