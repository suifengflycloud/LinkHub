package io.linkhub.storage;

import io.linkhub.common.model.SavedScript;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class SavedScriptRepository {

    private final JdbcTemplate jdbc;

    public SavedScriptRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<SavedScript> findAll() {
        return jdbc.query("SELECT * FROM saved_scripts ORDER BY updated_at DESC", this::mapRow);
    }

    public Optional<SavedScript> findById(String id) {
        List<SavedScript> rows = jdbc.query("SELECT * FROM saved_scripts WHERE id = ?", this::mapRow, id);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public SavedScript save(String id, String title, String folder, String connectionId, String dialect, String content, String description) {
        String scriptId = (id != null && !id.isBlank()) ? id : UUID.randomUUID().toString();
        String now = Instant.now().toString();
        String safeFolder = (folder == null || folder.isBlank()) ? "General" : folder.trim();
        String safeDialect = (dialect == null || dialect.isBlank()) ? "sql" : dialect.trim();

        if (findById(scriptId).isPresent()) {
            jdbc.update("""
                    UPDATE saved_scripts
                    SET title = ?, folder = ?, connection_id = ?, dialect = ?, content = ?, description = ?, updated_at = ?
                    WHERE id = ?
                    """,
                    title.trim(), safeFolder, connectionId, safeDialect, content, description, now, scriptId);
        } else {
            jdbc.update("""
                    INSERT INTO saved_scripts(id, title, folder, connection_id, dialect, content, description, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    scriptId, title.trim(), safeFolder, connectionId, safeDialect, content, description, now, now);
        }
        return findById(scriptId).orElseThrow();
    }

    public void delete(String id) {
        jdbc.update("DELETE FROM saved_scripts WHERE id = ?", id);
    }

    private SavedScript mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new SavedScript(
                rs.getString("id"),
                rs.getString("title"),
                rs.getString("folder"),
                rs.getString("connection_id"),
                rs.getString("dialect"),
                rs.getString("content"),
                rs.getString("description"),
                Instant.parse(rs.getString("created_at")),
                Instant.parse(rs.getString("updated_at"))
        );
    }
}
