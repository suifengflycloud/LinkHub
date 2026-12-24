package io.linkhub.common.model;

import java.time.Instant;

public record ObjectBucketInfo(
        String name,
        String region,
        String location,
        Instant creationDate
) {}
