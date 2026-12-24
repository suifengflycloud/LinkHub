package io.linkhub.common.model;

import java.time.Instant;

public record ObjectEntry(
        String key,
        String name,
        boolean folder,
        long size,
        String etag,
        String storageClass,
        Instant lastModified
) {}
