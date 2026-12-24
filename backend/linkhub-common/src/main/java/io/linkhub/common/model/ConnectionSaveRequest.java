package io.linkhub.common.model;

import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.enums.EnvironmentTag;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Map;

public record ConnectionSaveRequest(
        String id,
        @NotBlank String name,
        String groupName,
        @NotNull DataSourceType type,
        EnvironmentTag environment,
        String host,
        Integer port,
        String databaseName,
        String username,
        String password,
        String privateKey,
        String privateKeyPassphrase,
        String apiToken,
        boolean sslEnabled,
        boolean readOnly,
        String sshTunnelId,
        String colorTag,
        String notes,
        Map<String, String> extraOptions
) {}
