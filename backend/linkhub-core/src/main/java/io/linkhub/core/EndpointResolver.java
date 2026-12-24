package io.linkhub.core;

import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.exception.LinkHubException;
import io.linkhub.common.model.ConnectionProfile;
import io.linkhub.common.model.ConnectionSaveRequest;
import io.linkhub.common.model.ConnectionSecrets;
import io.linkhub.spi.ResolvedEndpoint;
import io.linkhub.storage.ConnectionRepository;
import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Resolves a stored connection into a runtime endpoint:
 * 1. Decrypts credentials transiently from the AES-256-GCM vault.
 * 2. If an SSH Bastion tunnel is linked, transparently establishes/reuses an encrypted local port forward.
 */
@Service
public class EndpointResolver {

    private final ConnectionRepository connectionRepository;
    private final DriverRegistry driverRegistry;

    public EndpointResolver(ConnectionRepository connectionRepository, DriverRegistry driverRegistry) {
        this.connectionRepository = connectionRepository;
        this.driverRegistry = driverRegistry;
    }

    public ResolvedEndpoint resolveById(String connectionId) {
        return resolveByIdInternal(connectionId, new HashSet<>());
    }

    private ResolvedEndpoint resolveByIdInternal(String connectionId, Set<String> visited) {
        if (!visited.add(connectionId)) {
            throw new LinkHubException("SSH_TUNNEL_CYCLE", "Cyclic SSH tunnel reference detected involving connection: " + connectionId);
        }
        ConnectionProfile profile = connectionRepository.findById(connectionId)
                .orElseThrow(() -> new LinkHubException("CONNECTION_NOT_FOUND", "Connection not found: " + connectionId));
        ConnectionSecrets secrets = connectionRepository.loadSecrets(connectionId);
        return applySshTunnelIfNeeded(profile, secrets, visited);
    }

    public ResolvedEndpoint resolveTransient(ConnectionSaveRequest req) {
        ConnectionSecrets existing = (req.id() != null && !req.id().isBlank())
                ? connectionRepository.loadSecrets(req.id())
                : ConnectionSecrets.empty();

        ConnectionSecrets secrets = new ConnectionSecrets(
                preferNew(req.password(), existing.password()),
                preferNew(req.privateKey(), existing.privateKey()),
                preferNew(req.privateKeyPassphrase(), existing.privateKeyPassphrase()),
                preferNew(req.apiToken(), existing.apiToken())
        );

        int port = (req.port() != null && req.port() > 0) ? req.port() : req.type().getDefaultPort();
        ConnectionProfile profile = new ConnectionProfile(
                req.id() != null ? req.id() : "transient-test",
                req.name(),
                req.groupName(),
                req.type().getCategory(),
                req.type(),
                req.environment(),
                req.host() == null ? "" : req.host().trim(),
                port,
                req.databaseName() == null ? "" : req.databaseName().trim(),
                req.username() == null ? "" : req.username().trim(),
                secrets.password() != null && !secrets.password().isEmpty(),
                secrets.privateKey() != null && !secrets.privateKey().isEmpty(),
                req.sslEnabled(),
                req.readOnly(),
                req.sshTunnelId(),
                req.colorTag(),
                req.notes(),
                req.extraOptions(),
                null,
                null,
                null
        );
        Set<String> visited = new HashSet<>();
        if (profile.id() != null && !profile.id().isBlank()) {
            visited.add(profile.id());
        }
        return applySshTunnelIfNeeded(profile, secrets, visited);
    }

    private ResolvedEndpoint applySshTunnelIfNeeded(ConnectionProfile profile, ConnectionSecrets secrets, Set<String> visited) {
        if (profile.type() == DataSourceType.SSH || profile.type() == DataSourceType.SQLITE
                || profile.sshTunnelId() == null || profile.sshTunnelId().isBlank()) {
            return ResolvedEndpoint.direct(profile, secrets);
        }
        ResolvedEndpoint sshEndpoint = resolveByIdInternal(profile.sshTunnelId(), visited);
        if (sshEndpoint.profile().type() != DataSourceType.SSH) {
            throw new LinkHubException("INVALID_SSH_TUNNEL",
                    "Configured tunnel connection '" + sshEndpoint.profile().name() + "' is not an SSH connection");
        }
        int localPort = driverRegistry.getSshDriver().openLocalPortForward(
                sshEndpoint,
                profile.host(),
                profile.port() > 0 ? profile.port() : profile.type().getDefaultPort()
        );
        return new ResolvedEndpoint(profile, secrets, "127.0.0.1", localPort);
    }

    private String preferNew(String candidate, String fallback) {
        return (candidate != null && !candidate.isEmpty()) ? candidate : fallback;
    }
}
