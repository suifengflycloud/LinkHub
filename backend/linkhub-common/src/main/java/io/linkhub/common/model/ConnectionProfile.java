package io.linkhub.common.model;

import io.linkhub.common.enums.DataSourceCategory;
import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.enums.EnvironmentTag;
import java.time.Instant;
import java.util.Map;

public record ConnectionProfile(
        String id,
        String name,
        String groupName,
        DataSourceCategory category,
        DataSourceType type,
        EnvironmentTag environment,
        String host,
        int port,
        String databaseName,
        String username,
        boolean hasPassword,
        boolean hasPrivateKey,
        boolean sslEnabled,
        boolean readOnly,
        String sshTunnelId,
        String colorTag,
        String notes,
        Map<String, String> extraOptions,
        Instant createdAt,
        Instant updatedAt,
        Instant lastConnectedAt
) {}
