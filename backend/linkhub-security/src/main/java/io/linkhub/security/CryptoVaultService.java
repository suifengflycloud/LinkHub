package io.linkhub.security;

import io.linkhub.common.exception.LinkHubException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;
import org.springframework.stereotype.Service;

/**
 * Memory-safe credential encryption engine using Argon2id KDF and AES-256-GCM authenticated encryption.
 * Sensitive key material is zeroed from memory immediately when locked.
 */
@Service
public class CryptoVaultService {

    public static final String CIPHER_SUITE = "AES-256-GCM";
    public static final String KDF_ALGORITHM = "Argon2id";
    private static final int KEY_LENGTH_BYTES = 32; // 256-bit
    private static final int GCM_IV_LENGTH_BYTES = 12; // 96-bit standard NIST IV
    private static final int GCM_TAG_LENGTH_BITS = 128;
    private static final int ARGON2_ITERATIONS = 3;
    private static final int ARGON2_MEMORY_KB = 65536; // 64 MiB
    private static final int ARGON2_PARALLELISM = 2;

    private final SecureRandom secureRandom = new SecureRandom();
    private volatile byte[] activeMasterKey;
    private volatile Instant lastActivityAt = Instant.now();
    private volatile int autoLockMinutes = 30;
    private volatile boolean customPassphraseSet = false;

    public record EncryptedPayload(String ciphertextB64, String ivB64) {}

    public byte[] generateSalt() {
        byte[] salt = new byte[16];
        secureRandom.nextBytes(salt);
        return salt;
    }

    public byte[] deriveKey(char[] passphrase, byte[] salt) {
        byte[] derived = new byte[KEY_LENGTH_BYTES];
        Argon2Parameters params = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withSalt(salt)
                .withIterations(ARGON2_ITERATIONS)
                .withMemoryAsKB(ARGON2_MEMORY_KB)
                .withParallelism(ARGON2_PARALLELISM)
                .build();
        Argon2BytesGenerator generator = new Argon2BytesGenerator();
        generator.init(params);
        CharBuffer charBuf = CharBuffer.wrap(passphrase);
        ByteBuffer byteBuf = StandardCharsets.UTF_8.encode(charBuf);
        byte[] pwdBytes = new byte[byteBuf.remaining()];
        byteBuf.get(pwdBytes);
        try {
            generator.generateBytes(pwdBytes, derived);
            return derived;
        } finally {
            Arrays.fill(pwdBytes, (byte) 0);
            if (byteBuf.hasArray()) {
                Arrays.fill(byteBuf.array(), (byte) 0);
            }
        }
    }

    public synchronized void unlockWithRawKey(byte[] keyBytes, boolean customPassphrase) {
        if (keyBytes == null || keyBytes.length != KEY_LENGTH_BYTES) {
            throw new LinkHubException("VAULT_INVALID_KEY", "Master key must be 256 bits");
        }
        wipeCurrentKey();
        this.activeMasterKey = Arrays.copyOf(keyBytes, keyBytes.length);
        this.customPassphraseSet = customPassphrase;
        this.lastActivityAt = Instant.now();
    }

    public synchronized void lock() {
        wipeCurrentKey();
    }

    public synchronized boolean isUnlocked() {
        if (activeMasterKey == null) {
            return false;
        }
        if (autoLockMinutes > 0 && Instant.now().isAfter(lastActivityAt.plusSeconds(autoLockMinutes * 60L))) {
            wipeCurrentKey();
            return false;
        }
        return true;
    }

    public boolean isCustomPassphraseSet() {
        return customPassphraseSet;
    }

    public int getAutoLockMinutes() {
        return autoLockMinutes;
    }

    public void setAutoLockMinutes(int autoLockMinutes) {
        this.autoLockMinutes = Math.max(0, autoLockMinutes);
    }

    public EncryptedPayload encrypt(String plaintext, String aadContext) {
        byte[] keyCopy = requireActiveKeyCopy();
        try {
            return encryptWithKey(plaintext, aadContext, keyCopy);
        } finally {
            Arrays.fill(keyCopy, (byte) 0);
        }
    }

    public EncryptedPayload encryptWithKey(String plaintext, String aadContext, byte[] key) {
        if (plaintext == null) {
            return null;
        }
        try {
            byte[] iv = new byte[GCM_IV_LENGTH_BYTES];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));
            if (aadContext != null && !aadContext.isEmpty()) {
                cipher.updateAAD(aadContext.getBytes(StandardCharsets.UTF_8));
            }
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return new EncryptedPayload(
                    Base64.getEncoder().encodeToString(encrypted),
                    Base64.getEncoder().encodeToString(iv)
            );
        } catch (GeneralSecurityException e) {
            throw new LinkHubException("VAULT_ENCRYPT_FAILED", "Failed to encrypt credential payload", e);
        }
    }

    public String decrypt(String ciphertextB64, String ivB64, String aadContext) {
        byte[] keyCopy = requireActiveKeyCopy();
        try {
            return decryptWithKey(ciphertextB64, ivB64, aadContext, keyCopy);
        } finally {
            Arrays.fill(keyCopy, (byte) 0);
        }
    }

    public String decryptWithKey(String ciphertextB64, String ivB64, String aadContext, byte[] key) {
        if (ciphertextB64 == null || ivB64 == null) {
            return null;
        }
        try {
            byte[] ciphertext = Base64.getDecoder().decode(ciphertextB64);
            byte[] iv = Base64.getDecoder().decode(ivB64);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));
            if (aadContext != null && !aadContext.isEmpty()) {
                cipher.updateAAD(aadContext.getBytes(StandardCharsets.UTF_8));
            }
            byte[] plainBytes = cipher.doFinal(ciphertext);
            return new String(plainBytes, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new LinkHubException("VAULT_DECRYPT_FAILED", "Credential decryption failed: invalid key or tampered ciphertext", e);
        }
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (GeneralSecurityException e) {
            throw new LinkHubException("HASH_ERROR", "SHA-256 unavailable", e);
        }
    }

    private synchronized byte[] requireActiveKeyCopy() {
        if (!isUnlocked()) {
            throw new LinkHubException("VAULT_LOCKED", "Credential vault is locked. Please unlock the vault first.");
        }
        this.lastActivityAt = Instant.now();
        return Arrays.copyOf(activeMasterKey, activeMasterKey.length);
    }

    private void wipeCurrentKey() {
        if (activeMasterKey != null) {
            Arrays.fill(activeMasterKey, (byte) 0);
            activeMasterKey = null;
        }
    }
}
