package io.linkhub.common.model;

/**
 * Decrypted runtime credentials held only transiently in memory while opening a connection.
 */
public record ConnectionSecrets(
        String password,
        String privateKey,
        String privateKeyPassphrase,
        String apiToken
) {
    public static ConnectionSecrets empty() {
        return new ConnectionSecrets(null, null, null, null);
    }
}
