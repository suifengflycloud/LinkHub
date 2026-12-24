package io.linkhub.storage;

import io.linkhub.common.model.GlobalSearchHit;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Powers the Cmd/Ctrl+K global command palette using SQLite FTS5 full-text search
 * across connections, saved scripts, and SQL execution history.
 */
@Repository
public class GlobalSearchRepository {

    private final JdbcTemplate jdbc;

    public GlobalSearchRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<GlobalSearchHit> search(String query, int limit) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        String trimmed = query.trim();
        int perBucket = Math.max(3, Math.min(limit, 30));
        List<GlobalSearchHit> results = new ArrayList<>();

        String like = "%" + trimmed + "%";
        results.addAll(jdbc.query("""
                SELECT id, name, type, host, environment
                FROM connections
                WHERE name LIKE ? OR host LIKE ? OR group_name LIKE ? OR type LIKE ?
                LIMIT ?
                """,
                (rs, i) -> new GlobalSearchHit(
                        rs.getString("id"),
                        "CONNECTION",
                        rs.getString("name"),
                        rs.getString("type") + " · " + rs.getString("environment"),
                        rs.getString("id"),
                        rs.getString("host")
                ),
                like, like, like, like, perBucket
        ));

        String ftsQuery = toSafeFtsPrefixQuery(trimmed);
        if (!ftsQuery.isEmpty()) {
            try {
                results.addAll(jdbc.query("""
                        SELECT s.id, s.title, s.folder, s.connection_id, substr(s.content, 1, 140) AS snippet
                        FROM saved_scripts_fts f
                        JOIN saved_scripts s ON s.rowid = f.rowid
                        WHERE saved_scripts_fts MATCH ?
                        LIMIT ?
                        """,
                        (rs, i) -> new GlobalSearchHit(
                                rs.getString("id"),
                                "SCRIPT",
                                rs.getString("title"),
                                "Saved Script · " + rs.getString("folder"),
                                rs.getString("connection_id"),
                                rs.getString("snippet")
                        ),
                        ftsQuery, perBucket
                ));

                results.addAll(jdbc.query("""
                        SELECT h.id, h.connection_id, h.connection_name, h.statement_type, substr(h.sql_text, 1, 160) AS snippet
                        FROM query_history_fts f
                        JOIN query_history h ON h.id = f.rowid
                        WHERE query_history_fts MATCH ?
                        ORDER BY h.id DESC
                        LIMIT ?
                        """,
                        (rs, i) -> new GlobalSearchHit(
                                String.valueOf(rs.getLong("id")),
                                "HISTORY",
                                rs.getString("statement_type") + " · " + rs.getString("connection_name"),
                                "Query History",
                                rs.getString("connection_id"),
                                rs.getString("snippet")
                        ),
                        ftsQuery, perBucket
                ));
            } catch (Exception ignored) {
                // Gracefully degrade if user enters special FTS5 punctuation
            }
        }
        return results;
    }

    private String toSafeFtsPrefixQuery(String raw) {
        String cleaned = raw.replaceAll("[^\\p{L}\\p{N}_]+", " ").trim();
        if (cleaned.isEmpty()) return "";
        String[] tokens = cleaned.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tokens.length; i++) {
            if (i > 0) sb.append(" AND ");
            sb.append(tokens[i]).append("*");
        }
        return sb.toString();
    }
}
