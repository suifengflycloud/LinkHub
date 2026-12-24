package io.linkhub.common.model;

import java.util.Map;

public record ConnectionTestResult(
        boolean connected,
        long latencyMs,
        String serverVersion,
        String hostFingerprint,
        String message,
        Map<String, String> metadata
) {}
