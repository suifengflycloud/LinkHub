package io.linkhub.common.model;

import java.util.List;
import java.util.Map;

public record VectorSearchRequest(
        String connectionId,
        String collectionName,
        List<Double> vector,
        int topK,
        Map<String, Object> filter,
        boolean withPayload,
        boolean withVector
) {
    public int effectiveTopK() {
        return topK <= 0 ? 10 : Math.min(topK, 200);
    }
}
