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
        Boolean intact = jdbc.query(
                "SELECT action, connection_id, environment, risk_level, summary, success, prev_hash, entry_hash, created_at FROM audit_logs ORDER BY id ASC",
                rs -> {
                    String expectedPrev = GENESIS_HASH;
                    while (rs.next()) {
                        String prevHash = rs.getString("prev_hash");
                        if (!expectedPrev.equals(prevHash)) {
                            return false;
                        }
                        String canonical = prevHash + "|" + rs.getString("action") + "|"
                                + nonNull(rs.getString("connection_id")) + "|"
                                + nonNull(rs.getString("environment")) + "|"
                                + rs.getString("risk_level") + "|"
                                + rs.getString("summary") + "|"
                                + (rs.getInt("success") == 1) + "|"
                                + rs.getString("created_at");
                        String entryHash = rs.getString("entry_hash");
                        if (!CryptoVaultService.sha256Hex(canonical).equals(entryHash)) {
                            return false;
                        }
                        expectedPrev = entryHash;
                    }
                    return true;
                }
        );
        return Boolean.TRUE.equals(intact);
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
