package io.linkhub.common.model;

import java.util.List;
import java.util.Map;

public record VectorProjectionResult(
        String method,
        int originalDimension,
        double varianceExplainedPct,
        List<ProjectedPoint> points
) {
    public record ProjectedPoint(
            String id,
            boolean isQuery,
            double x,
            double y,
            double score,
            Map<String, Object> payload
    ) {}
}
