package io.linkhub.common.model;

public record PresignedUrlResult(
        String bucket,
        String key,
        String url,
        int expiresInSeconds
) {}
