package io.linkhub.common.model;

public record ServerMetrics(
        String hostname,
        String osInfo,
        String kernel,
        String uptime,
        double cpuUsagePercent,
        double load1m,
        double load5m,
        double load15m,
        long memoryTotalMb,
        long memoryUsedMb,
        double diskUsagePercent,
        String diskSummary
) {}
