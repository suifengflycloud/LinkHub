package io.linkhub.common.model;

import java.util.List;

public record ExplainPlanTree(
        String dialect,
        boolean hasFullTableScan,
        List<String> recommendations,
        List<PlanNode> roots,
        String rawOutput
) {
    public record PlanNode(
            String id,
            String operation,
            String relation,
            String accessType, // INDEX, FULL_SCAN, JOIN, SORT, FILTER, OTHER
            String indexName,
            Double estimatedCost,
            Long estimatedRows,
            String detail,
            String warning,
            List<PlanNode> children
    ) {}
}
