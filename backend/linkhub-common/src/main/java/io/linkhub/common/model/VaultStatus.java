package io.linkhub.common.model;

public record VaultStatus(
        boolean initialized,
        boolean unlocked,
        boolean customPassphraseSet,
        String cipherSuite,
        String kdfAlgorithm,
        int autoLockMinutes
) {}
