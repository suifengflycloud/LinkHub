package io.linkhub.storage;

import io.linkhub.common.enums.SqlRiskLevel;
import io.linkhub.common.model.AuditLogEntry;
import io.linkhub.security.CryptoVaultService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Tamper-evident local audit trail using a SHA-256 hash chain over sequential entries.
 */
@Repository
public class AuditLogRepository {

    private static final String GENESIS_HASH = "0000000000000000000000000000000000000000000000000000000000000000";

    private final JdbcTemplate jdbc;

    public AuditLogRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public synchronized void append(
            String action,
            String connectionId,
            String connectionName,
            String environment,
            SqlRiskLevel riskLevel,
            String summary,
            String detail,
            boolean success,
            long durationMs
    ) {
        String prevHash = findLatestHash();
        String createdAt = Instant.now().toString();
        String safeRisk = riskLevel == null ? SqlRiskLevel.SAFE.name() : riskLevel.name();
        String canonical = prevHash + "|" + action + "|" + nonNull(connectionId) + "|" + nonNull(environment)
                + "|" + safeRisk + "|" + summary + "|" + success + "|" + createdAt;
        String entryHash = CryptoVaultService.sha256Hex(canonical);

        jdbc.update("""
                INSERT INTO audit_logs(
                    action, connection_id, connection_name, environment, risk_level,
                    summary, detail, success, duration_ms, prev_hash, entry_hash, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                action, connectionId, connectionName, environment, safeRisk,
                summary, detail, success ? 1 : 0, durationMs, prevHash, entryHash, createdAt
        );
    }

    public List<AuditLogEntry> findRecent(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        return jdbc.query("SELECT * FROM audit_logs ORDER BY id DESC LIMIT ?", this::mapRow, safeLimit);
    }

    public boolean verifyChainIntegrity() {
        List<AuditLogEntry> entries = jdbc.query("SELECT * FROM audit_logs ORDER BY id ASC", this::mapRow);
        String expectedPrev = GENESIS_HASH;
        for (AuditLogEntry e : entries) {
            if (!expectedPrev.equals(e.prevHash())) {
                return false;
            }
            String canonical = e.prevHash() + "|" + e.action() + "|" + nonNull(e.connectionId()) + "|"
                    + nonNull(e.environment()) + "|" + e.riskLevel().name() + "|" + e.summary() + "|"
                    + e.success() + "|" + e.createdAt().toString();
            String recomputed = CryptoVaultService.sha256Hex(canonical);
            if (!recomputed.equals(e.entryHash())) {
                return false;
            }
            expectedPrev = e.entryHash();
        }
        return true;
    }

    private String findLatestHash() {
        List<String> rows = jdbc.queryForList("SELECT entry_hash FROM audit_logs ORDER BY id DESC LIMIT 1", String.class);
        return rows.isEmpty() ? GENESIS_HASH : rows.getFirst();
    }

    private AuditLogEntry mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new AuditLogEntry(
                rs.getLong("id"),
                rs.getString("action"),
                rs.getString("connection_id"),
                rs.getString("connection_name"),
                rs.getString("environment"),
                SqlRiskLevel.valueOf(rs.getString("risk_level")),
                rs.getString("summary"),
                rs.getString("detail"),
                rs.getInt("success") == 1,
                rs.getLong("duration_ms"),
                rs.getString("prev_hash"),
                rs.getString("entry_hash"),
                Instant.parse(rs.getString("created_at"))
        );
    }

    private String nonNull(String s) {
        return s == null ? "" : s;
    }
}
