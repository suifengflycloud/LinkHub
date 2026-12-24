package io.linkhub.common.model;

import java.util.List;
import java.util.Map;

public record VectorCollectionInfo(
        String name,
        long pointsCount,
        int vectorDimension,
        String distanceMetric,
        String status,
        Map<String, Object> metadata
) {}
