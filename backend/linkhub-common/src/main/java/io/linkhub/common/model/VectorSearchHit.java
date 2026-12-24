package io.linkhub.common.model;

import java.util.List;
import java.util.Map;

public record VectorSearchHit(
        String id,
        double score,
        Map<String, Object> payload,
        List<Double> vector
) {}
