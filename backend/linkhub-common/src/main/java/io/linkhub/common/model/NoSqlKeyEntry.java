package io.linkhub.common.model;

import java.util.List;
import java.util.Map;

public record NoSqlKeyEntry(
        String key,
        String type,
        long ttlSeconds,
        Long memoryBytes,
        Object value
) {}
