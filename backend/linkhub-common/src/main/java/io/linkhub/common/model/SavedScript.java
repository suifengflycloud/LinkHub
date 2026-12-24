package io.linkhub.common.model;

import java.time.Instant;

public record SavedScript(
        String id,
        String title,
        String folder,
        String connectionId,
        String dialect,
        String content,
        String description,
        Instant createdAt,
        Instant updatedAt
) {}
