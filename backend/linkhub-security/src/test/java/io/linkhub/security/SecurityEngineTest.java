package io.linkhub.security;

import static org.junit.jupiter.api.Assertions.*;

import io.linkhub.common.enums.EnvironmentTag;
import io.linkhub.common.enums.SqlRiskLevel;
import io.linkhub.common.exception.LinkHubException;
import org.junit.jupiter.api.Test;

class SecurityEngineTest {

    @Test
    void argon2idAndAes256GcmVaultRoundTripAndTamperDetection() {
        CryptoVaultService vault = new CryptoVaultService();
        byte[] salt = vault.generateSalt();
        byte[] key = vault.deriveKey("SuperSecret#LinkHub2026".toCharArray(), salt);
        vault.unlockWithRawKey(key, true);

        CryptoVaultService.EncryptedPayload payload = vault.encrypt("db_prod_password_!@#", "conn-1:password");
        assertNotNull(payload);
        assertNotEquals("db_prod_password_!@#", payload.ciphertextB64());

        String plain = vault.decrypt(payload.ciphertextB64(), payload.ivB64(), "conn-1:password");
        assertEquals("db_prod_password_!@#", plain);

        // Wrong AAD must fail GCM authentication tag verification
        assertThrows(LinkHubException.class, () ->
                vault.decrypt(payload.ciphertextB64(), payload.ivB64(), "conn-2:password"));

        // Locking wipes key and prevents decryption
        vault.lock();
        assertFalse(vault.isUnlocked());
        assertThrows(LinkHubException.class, () ->
                vault.decrypt(payload.ciphertextB64(), payload.ivB64(), "conn-1:password"));
    }

    @Test
    void sqlSafetyAnalyzerCatchesCriticalMutationsAndReadOnlyBlocks() {
        SqlSafetyAnalyzer analyzer = new SqlSafetyAnalyzer();

        var safe = analyzer.analyze("SELECT id, email FROM users WHERE id = 10", EnvironmentTag.PROD, true);
        assertEquals(SqlRiskLevel.SAFE, safe.riskLevel());
        assertFalse(safe.blockedByReadOnly());
        assertFalse(safe.requiresConfirmation());

        var deleteAll = analyzer.analyze("DELETE FROM orders", EnvironmentTag.DEV, false);
        assertEquals(SqlRiskLevel.CRITICAL, deleteAll.riskLevel());
        assertTrue(deleteAll.requiresConfirmation());

        var updateAll = analyzer.analyze("UPDATE users SET tier = 'FREE'", EnvironmentTag.DEV, false);
        assertEquals(SqlRiskLevel.CRITICAL, updateAll.riskLevel());
        assertTrue(updateAll.requiresConfirmation());

        var prodReadOnlyWrite = analyzer.analyze("INSERT INTO orders(id) VALUES (1)", EnvironmentTag.PROD, true);
        assertTrue(prodReadOnlyWrite.blockedByReadOnly());
    }

    @Test
    void dataMaskingRedactsPiiAndSecrets() {
        DataMaskingService masking = new DataMaskingService();
        assertTrue(masking.isSensitiveColumn("email"));
        assertTrue(masking.isSensitiveColumn("phone_number"));
        assertTrue(masking.isSensitiveColumn("api_token_hash"));
        assertFalse(masking.isSensitiveColumn("order_no"));

        assertEquals("••••••••••••", masking.maskValue("api_token_hash", "lh_live_123456"));
        assertEquals("al***@acme-cloud.io", masking.maskValue("email", "alex.vance@acme-cloud.io"));
        assertEquals("+86 138****8888", masking.maskValue("phone_number", "+86 13812348888"));
    }

    @Test
    void originValidationBlocksCraftedBypassOrigins() {
        assertTrue(LocalIpcAuthFilter.isAllowedOrigin("http://localhost:5173"));
        assertTrue(LocalIpcAuthFilter.isAllowedOrigin("http://127.0.0.1:18420"));
        assertTrue(LocalIpcAuthFilter.isAllowedOrigin("tauri://localhost"));
        assertTrue(LocalIpcAuthFilter.isAllowedOrigin("http://tauri.localhost"));
        assertTrue(LocalIpcAuthFilter.isAllowedOrigin("https://tauri.localhost"));

        // Crafted prefix bypass attacks must all be rejected
        assertFalse(LocalIpcAuthFilter.isAllowedOrigin("http://localhost:80@evil.com"));
        assertFalse(LocalIpcAuthFilter.isAllowedOrigin("http://127.0.0.1:1234.evil.com"));
        assertFalse(LocalIpcAuthFilter.isAllowedOrigin("http://localhost.evil.com"));
        assertFalse(LocalIpcAuthFilter.isAllowedOrigin("http://localhost:5173/extra/path"));
        assertFalse(LocalIpcAuthFilter.isAllowedOrigin("javascript://localhost:5173"));
        assertFalse(LocalIpcAuthFilter.isAllowedOrigin("https://evil.example.com"));
    }

    @Test
    void sqlSafetyAnalyzerCatchesWritableCtesChainedWritesAndPragmaMutations() {
        SqlSafetyAnalyzer analyzer = new SqlSafetyAnalyzer();

        // PostgreSQL writable CTE
        var writableCte = analyzer.analyze(
                "WITH deleted AS (DELETE FROM orders RETURNING *) SELECT * FROM deleted",
                EnvironmentTag.PROD,
                true
        );
        assertTrue(writableCte.writeOperation());
        assertTrue(writableCte.blockedByReadOnly());

        // Chained DROP after SELECT
        var chainedDrop = analyzer.analyze("SELECT 1; DROP TABLE users", EnvironmentTag.PROD, true);
        assertTrue(chainedDrop.writeOperation());
        assertTrue(chainedDrop.blockedByReadOnly());
        assertEquals(SqlRiskLevel.CRITICAL, chainedDrop.riskLevel());

        // PRAGMA assignment write
        var pragmaWrite = analyzer.analyze("PRAGMA journal_mode = OFF", EnvironmentTag.PROD, true);
        assertTrue(pragmaWrite.writeOperation());
        assertTrue(pragmaWrite.blockedByReadOnly());

        // Legitimate SELECT with keyword inside string literal must remain SAFE
        var stringLiteral = analyzer.analyze("SELECT 'DELETE FROM orders' AS sample_label", EnvironmentTag.PROD, true);
        assertFalse(stringLiteral.writeOperation());
        assertFalse(stringLiteral.blockedByReadOnly());
        assertEquals(SqlRiskLevel.SAFE, stringLiteral.riskLevel());
    }
}
