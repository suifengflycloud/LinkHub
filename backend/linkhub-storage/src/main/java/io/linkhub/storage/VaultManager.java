package io.linkhub.storage;

import io.linkhub.common.exception.LinkHubException;
import io.linkhub.common.model.VaultStatus;
import io.linkhub.security.CryptoVaultService;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Coordinates the encrypted credential vault lifecycle:
 * - Out-of-the-box local machine key stored with 0600 permissions for instant zero-friction startup.
 * - Optional upgrade to a user-chosen Argon2id master passphrase that atomically re-encrypts all stored secrets.
 */
@Service
public class VaultManager {

    private static final Logger log = LoggerFactory.getLogger(VaultManager.class);
    private static final String VERIFY_SENTINEL = "LINKHUB-VAULT-VERIFIED-V1";
    private static final String VERIFY_AAD = "vault:sentinel";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate txTemplate;
    private final CryptoVaultService crypto;
    private final Path localKeyFile;

    public VaultManager(JdbcTemplate jdbc, TransactionTemplate txTemplate, CryptoVaultService crypto, Path linkhubDataDir) {
        this.jdbc = jdbc;
        this.txTemplate = txTemplate;
        this.crypto = crypto;
        this.localKeyFile = linkhubDataDir.resolve(".vault.key");
    }

    @PostConstruct
    public void bootstrapVault() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM vault_meta WHERE id = 1");
        if (rows.isEmpty()) {
            initializeDefaultLocalVault();
            return;
        }
        Map<String, Object> meta = rows.getFirst();
        boolean customPass = ((Number) meta.get("custom_passphrase")).intValue() == 1;
        int autoLock = ((Number) meta.get("auto_lock_minutes")).intValue();
        crypto.setAutoLockMinutes(autoLock);

        if (!customPass && Files.exists(localKeyFile)) {
            try {
                byte[] keyBytes = Base64.getDecoder().decode(Files.readString(localKeyFile).trim());
                try {
                    verifyAndUnlock(keyBytes, meta, false);
                } finally {
                    Arrays.fill(keyBytes, (byte) 0);
                }
            } catch (Exception e) {
                log.warn("Could not auto-unlock local vault key: {}", e.getMessage());
            }
        }
    }

    private void initializeDefaultLocalVault() {
        byte[] salt = crypto.generateSalt();
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        try {
            persistLocalKeyFile(key);
            CryptoVaultService.EncryptedPayload sentinel = crypto.encryptWithKey(VERIFY_SENTINEL, VERIFY_AAD, key);
            String now = Instant.now().toString();
            jdbc.update("""
                    INSERT INTO vault_meta(id, salt_b64, verify_ciphertext_b64, verify_iv_b64, custom_passphrase, auto_lock_minutes, created_at, updated_at)
                    VALUES (1, ?, ?, ?, 0, 30, ?, ?)
                    """,
                    Base64.getEncoder().encodeToString(salt),
                    sentinel.ciphertextB64(),
                    sentinel.ivB64(),
                    now,
                    now
            );
            crypto.unlockWithRawKey(key, false);
            log.info("Initialized AES-256-GCM credential vault with local 0600 key");
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    private void persistLocalKeyFile(byte[] key) {
        try {
            Files.writeString(localKeyFile, Base64.getEncoder().encodeToString(key));
            try {
                Files.setPosixFilePermissions(localKeyFile, Set.of(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE
                ));
            } catch (UnsupportedOperationException ignored) {
                // Non-POSIX OS (Windows)
            }
        } catch (IOException e) {
            throw new LinkHubException("VAULT_KEYFILE_ERROR", "Failed to write local vault key file", e);
        }
    }

    public synchronized VaultStatus getStatus() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT custom_passphrase, auto_lock_minutes FROM vault_meta WHERE id = 1");
        boolean initialized = !rows.isEmpty();
        boolean customPass = initialized && ((Number) rows.getFirst().get("custom_passphrase")).intValue() == 1;
        int autoLock = initialized ? ((Number) rows.getFirst().get("auto_lock_minutes")).intValue() : 30;
        return new VaultStatus(
                initialized,
                crypto.isUnlocked(),
                customPass,
                CryptoVaultService.CIPHER_SUITE,
                CryptoVaultService.KDF_ALGORITHM,
                autoLock
        );
    }

    public synchronized VaultStatus unlock(char[] passphrase) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM vault_meta WHERE id = 1");
            if (rows.isEmpty()) {
                initializeDefaultLocalVault();
                return getStatus();
            }
            Map<String, Object> meta = rows.getFirst();
            boolean customPass = ((Number) meta.get("custom_passphrase")).intValue() == 1;
            if (!customPass) {
                if (!Files.exists(localKeyFile)) {
                    throw new LinkHubException("VAULT_KEY_MISSING", "Local vault key file is missing");
                }
                try {
                    byte[] key = Base64.getDecoder().decode(Files.readString(localKeyFile).trim());
                    try {
                        verifyAndUnlock(key, meta, false);
                    } finally {
                        Arrays.fill(key, (byte) 0);
                    }
                    return getStatus();
                } catch (IOException e) {
                    throw new LinkHubException("VAULT_UNLOCK_FAILED", "Failed to read local vault key", e);
                }
            }

            if (passphrase == null || passphrase.length == 0) {
                throw new LinkHubException("VAULT_PASSPHRASE_REQUIRED", "Master passphrase is required to unlock vault");
            }
            byte[] salt = Base64.getDecoder().decode((String) meta.get("salt_b64"));
            byte[] derived = crypto.deriveKey(passphrase, salt);
            try {
                verifyAndUnlock(derived, meta, true);
            } finally {
                Arrays.fill(derived, (byte) 0);
            }
            return getStatus();
        } finally {
            if (passphrase != null) {
                Arrays.fill(passphrase, '\0');
            }
        }
    }

    public synchronized VaultStatus setMasterPassphrase(char[] newPassphrase, int autoLockMinutes) {
        try {
            if (!crypto.isUnlocked()) {
                throw new LinkHubException("VAULT_LOCKED", "Unlock the vault before setting a master passphrase");
            }
            if (newPassphrase == null || newPassphrase.length < 6) {
                throw new LinkHubException("WEAK_PASSPHRASE", "Master passphrase must be at least 6 characters");
            }

            byte[] newSalt = crypto.generateSalt();
            byte[] newKey = crypto.deriveKey(newPassphrase, newSalt);
            int safeAutoLock = Math.max(1, autoLockMinutes);
            try {
                // Atomically re-encrypt all stored credentials and update vault_meta inside one SQLite transaction
                txTemplate.executeWithoutResult(status -> {
                    List<Map<String, Object>> entries = jdbc.queryForList(
                            "SELECT connection_id, field_name, ciphertext_b64, iv_b64 FROM credential_vault"
                    );
                    String now = Instant.now().toString();
                    for (Map<String, Object> row : entries) {
                        String connId = (String) row.get("connection_id");
                        String field = (String) row.get("field_name");
                        String aad = connId + ":" + field;
                        String plaintext = crypto.decrypt((String) row.get("ciphertext_b64"), (String) row.get("iv_b64"), aad);
                        CryptoVaultService.EncryptedPayload reEncrypted = crypto.encryptWithKey(plaintext, aad, newKey);
                        jdbc.update("""
                                UPDATE credential_vault SET ciphertext_b64 = ?, iv_b64 = ?, updated_at = ?
                                WHERE connection_id = ? AND field_name = ?
                                """,
                                reEncrypted.ciphertextB64(), reEncrypted.ivB64(), now, connId, field
                        );
                    }

                    CryptoVaultService.EncryptedPayload sentinel = crypto.encryptWithKey(VERIFY_SENTINEL, VERIFY_AAD, newKey);
                    jdbc.update("""
                            UPDATE vault_meta
                            SET salt_b64 = ?, verify_ciphertext_b64 = ?, verify_iv_b64 = ?,
                                custom_passphrase = 1, auto_lock_minutes = ?, updated_at = ?
                            WHERE id = 1
                            """,
                            Base64.getEncoder().encodeToString(newSalt),
                            sentinel.ciphertextB64(),
                            sentinel.ivB64(),
                            safeAutoLock,
                            now
                    );
                });

                crypto.setAutoLockMinutes(safeAutoLock);
                crypto.unlockWithRawKey(newKey, true);

                try {
                    Files.deleteIfExists(localKeyFile);
                } catch (IOException ignored) {
                    // Best effort removal of local key file once user passphrase is active
                }
                return getStatus();
            } finally {
                Arrays.fill(newKey, (byte) 0);
            }
        } finally {
            if (newPassphrase != null) {
                Arrays.fill(newPassphrase, '\0');
            }
        }
    }

    public synchronized VaultStatus lock() {
        crypto.lock();
        return getStatus();
    }

    private void verifyAndUnlock(byte[] candidateKey, Map<String, Object> meta, boolean customPass) {
        String cipher = (String) meta.get("verify_ciphertext_b64");
        String iv = (String) meta.get("verify_iv_b64");
        String plain = crypto.decryptWithKey(cipher, iv, VERIFY_AAD, candidateKey);
        if (!VERIFY_SENTINEL.equals(plain)) {
            throw new LinkHubException("VAULT_BAD_PASSPHRASE", "Invalid master passphrase");
        }
        crypto.unlockWithRawKey(candidateKey, customPass);
    }
}
