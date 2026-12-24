package io.linkhub.common.model;

public record GlobalSearchHit(
        String id,
        String kind,
        String title,
        String subtitle,
        String connectionId,
        String snippet
) {}
