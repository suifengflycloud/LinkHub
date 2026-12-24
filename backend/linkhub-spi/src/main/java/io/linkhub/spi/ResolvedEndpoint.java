package io.linkhub.spi;

import io.linkhub.common.model.ConnectionProfile;
import io.linkhub.common.model.ConnectionSecrets;

/**
 * Runtime connection target after vault decryption and optional SSH tunnel binding.
 */
public record ResolvedEndpoint(
        ConnectionProfile profile,
        ConnectionSecrets secrets,
        String effectiveHost,
        int effectivePort
) {
    public static ResolvedEndpoint direct(ConnectionProfile profile, ConnectionSecrets secrets) {
        return new ResolvedEndpoint(profile, secrets, profile.host(), profile.port());
    }
}
