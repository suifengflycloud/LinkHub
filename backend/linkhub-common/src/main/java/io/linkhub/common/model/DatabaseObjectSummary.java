package io.linkhub.common.model;

public record DatabaseObjectSummary(
        String name,
        String type,
        String schema,
        Long rowCount,
        String comment
) {}
