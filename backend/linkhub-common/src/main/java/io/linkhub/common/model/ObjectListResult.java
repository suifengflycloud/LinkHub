package io.linkhub.common.model;

import java.util.List;

public record ObjectListResult(
        String bucket,
        String prefix,
        List<ObjectEntry> entries,
        boolean truncated,
        String nextContinuationToken
) {}
