package io.linkhub.storage;

import io.linkhub.common.model.QueryHistoryEntry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class QueryHistoryRepository {

    private final JdbcTemplate jdbc;

    public QueryHistoryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void record(
            String connectionId,
            String connectionName,
            String databaseName,
            String sqlText,
            String statementType,
            boolean success,
            long rowCount,
            long executionTimeMs,
            String errorMessage
    ) {
        jdbc.update("""
                INSERT INTO query_history(
                    connection_id, connection_name, database_name, sql_text,
                    statement_type, success, row_count, execution_time_ms, error_message, executed_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                connectionId,
                connectionName,
                databaseName,
                sqlText,
                statementType,
                success ? 1 : 0,
                rowCount,
                executionTimeMs,
                errorMessage,
                Instant.now().toString()
        );
    }

    public List<QueryHistoryEntry> findRecent(String connectionId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        if (connectionId != null && !connectionId.isBlank()) {
            return jdbc.query(
                    "SELECT * FROM query_history WHERE connection_id = ? ORDER BY id DESC LIMIT ?",
                    this::mapRow, connectionId, safeLimit
            );
        }
        return jdbc.query("SELECT * FROM query_history ORDER BY id DESC LIMIT ?", this::mapRow, safeLimit);
    }

    private QueryHistoryEntry mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new QueryHistoryEntry(
                rs.getLong("id"),
                rs.getString("connection_id"),
                rs.getString("connection_name"),
                rs.getString("database_name"),
                rs.getString("sql_text"),
                rs.getString("statement_type"),
                rs.getInt("success") == 1,
                rs.getLong("row_count"),
                rs.getLong("execution_time_ms"),
                rs.getString("error_message"),
                Instant.parse(rs.getString("executed_at"))
        );
    }
}
