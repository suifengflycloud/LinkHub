package io.linkhub.storage;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.linkhub.common.enums.DataSourceCategory;
import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.enums.EnvironmentTag;
import io.linkhub.common.exception.LinkHubException;
import io.linkhub.common.model.ConnectionProfile;
import io.linkhub.common.model.ConnectionSaveRequest;
import io.linkhub.common.model.ConnectionSecrets;
import io.linkhub.security.CryptoVaultService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ConnectionRepository {

    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final CryptoVaultService crypto;
    private final ObjectMapper objectMapper;

    public ConnectionRepository(JdbcTemplate jdbc, CryptoVaultService crypto, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.objectMapper = objectMapper;
    }

    public List<ConnectionProfile> findAll() {
        return jdbc.query("""
                SELECT c.*,
                       EXISTS(SELECT 1 FROM credential_vault v WHERE v.connection_id = c.id AND v.field_name = 'password') AS has_password,
                       EXISTS(SELECT 1 FROM credential_vault v WHERE v.connection_id = c.id AND v.field_name = 'privateKey') AS has_private_key
                FROM connections c
                ORDER BY c.group_name ASC, c.name ASC
                """, this::mapRow);
    }

    public Optional<ConnectionProfile> findById(String id) {
        List<ConnectionProfile> list = jdbc.query("""
                SELECT c.*,
                       EXISTS(SELECT 1 FROM credential_vault v WHERE v.connection_id = c.id AND v.field_name = 'password') AS has_password,
                       EXISTS(SELECT 1 FROM credential_vault v WHERE v.connection_id = c.id AND v.field_name = 'privateKey') AS has_private_key
                FROM connections c
                WHERE c.id = ?
                """, this::mapRow, id);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.getFirst());
    }

    public ConnectionProfile save(ConnectionSaveRequest req) {
        String id = (req.id() != null && !req.id().isBlank()) ? req.id() : UUID.randomUUID().toString();
        boolean exists = findById(id).isPresent();
        String now = Instant.now().toString();
        String groupName = (req.groupName() == null || req.groupName().isBlank()) ? "Default" : req.groupName().trim();
        EnvironmentTag env = req.environment() == null ? EnvironmentTag.DEV : req.environment();
        int port = (req.port() != null && req.port() > 0) ? req.port() : req.type().getDefaultPort();
        String extraJson = serializeMap(req.extraOptions());

        if (exists) {
            jdbc.update("""
                    UPDATE connections
                    SET name = ?, group_name = ?, category = ?, type = ?, environment = ?,
                        host = ?, port = ?, database_name = ?, username = ?, ssl_enabled = ?,
                        read_only = ?, ssh_tunnel_id = ?, color_tag = ?, notes = ?, extra_options_json = ?,
                        updated_at = ?
                    WHERE id = ?
                    """,
                    req.name().trim(),
                    groupName,
                    req.type().getCategory().name(),
                    req.type().name(),
                    env.name(),
                    nonNull(req.host()),
                    port,
                    nonNull(req.databaseName()),
                    nonNull(req.username()),
                    req.sslEnabled() ? 1 : 0,
                    req.readOnly() ? 1 : 0,
                    emptyToNull(req.sshTunnelId()),
                    emptyToNull(req.colorTag()),
                    emptyToNull(req.notes()),
                    extraJson,
                    now,
                    id
            );
        } else {
            jdbc.update("""
                    INSERT INTO connections(
                        id, name, group_name, category, type, environment,
                        host, port, database_name, username, ssl_enabled,
                        read_only, ssh_tunnel_id, color_tag, notes, extra_options_json,
                        created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    id,
                    req.name().trim(),
                    groupName,
                    req.type().getCategory().name(),
                    req.type().name(),
                    env.name(),
                    nonNull(req.host()),
                    port,
                    nonNull(req.databaseName()),
                    nonNull(req.username()),
                    req.sslEnabled() ? 1 : 0,
                    req.readOnly() ? 1 : 0,
                    emptyToNull(req.sshTunnelId()),
                    emptyToNull(req.colorTag()),
                    emptyToNull(req.notes()),
                    extraJson,
                    now,
                    now
            );
        }

        upsertSecretIfProvided(id, "password", req.password(), now);
        upsertSecretIfProvided(id, "privateKey", req.privateKey(), now);
        upsertSecretIfProvided(id, "privateKeyPassphrase", req.privateKeyPassphrase(), now);
        upsertSecretIfProvided(id, "apiToken", req.apiToken(), now);

        return findById(id).orElseThrow();
    }

    public void updateLastConnected(String id) {
        jdbc.update("UPDATE connections SET last_connected_at = ? WHERE id = ?", Instant.now().toString(), id);
    }

    public void updateReadOnly(String id, boolean readOnly) {
        jdbc.update("UPDATE connections SET read_only = ?, updated_at = ? WHERE id = ?",
                readOnly ? 1 : 0, Instant.now().toString(), id);
    }

    public void delete(String id) {
        jdbc.update("DELETE FROM connections WHERE id = ?", id);
    }

    public ConnectionSecrets loadSecrets(String connectionId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT field_name, ciphertext_b64, iv_b64 FROM credential_vault WHERE connection_id = ?",
                connectionId
        );
        if (rows.isEmpty()) {
            return ConnectionSecrets.empty();
        }
        Map<String, String> decrypted = new HashMap<>();
        for (Map<String, Object> row : rows) {
            String field = (String) row.get("field_name");
            String cipher = (String) row.get("ciphertext_b64");
            String iv = (String) row.get("iv_b64");
            decrypted.put(field, crypto.decrypt(cipher, iv, connectionId + ":" + field));
        }
        return new ConnectionSecrets(
                decrypted.get("password"),
                decrypted.get("privateKey"),
                decrypted.get("privateKeyPassphrase"),
                decrypted.get("apiToken")
        );
    }

    private void upsertSecretIfProvided(String connectionId, String field, String value, String now) {
        if (value == null || value.isEmpty()) {
            return;
        }
        CryptoVaultService.EncryptedPayload payload = crypto.encrypt(value, connectionId + ":" + field);
        jdbc.update("""
                INSERT INTO credential_vault(connection_id, field_name, ciphertext_b64, iv_b64, updated_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(connection_id, field_name) DO UPDATE SET
                    ciphertext_b64 = excluded.ciphertext_b64,
                    iv_b64 = excluded.iv_b64,
                    updated_at = excluded.updated_at
                """,
                connectionId, field, payload.ciphertextB64(), payload.ivB64(), now
        );
    }

    private ConnectionProfile mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new ConnectionProfile(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("group_name"),
                DataSourceCategory.valueOf(rs.getString("category")),
                DataSourceType.valueOf(rs.getString("type")),
                EnvironmentTag.valueOf(rs.getString("environment")),
                rs.getString("host"),
                rs.getInt("port"),
                rs.getString("database_name"),
                rs.getString("username"),
                rs.getInt("has_password") == 1,
                rs.getInt("has_private_key") == 1,
                rs.getInt("ssl_enabled") == 1,
                rs.getInt("read_only") == 1,
                rs.getString("ssh_tunnel_id"),
                rs.getString("color_tag"),
                rs.getString("notes"),
                deserializeMap(rs.getString("extra_options_json")),
                parseInstant(rs.getString("created_at")),
                parseInstant(rs.getString("updated_at")),
                parseInstant(rs.getString("last_connected_at"))
        );
    }

    private String serializeMap(Map<String, String> map) {
        try {
            return objectMapper.writeValueAsString(map == null ? Map.of() : map);
        } catch (Exception e) {
            throw new LinkHubException("JSON_SERIALIZE_ERROR", "Failed to serialize connection options", e);
        }
    }

    private Map<String, String> deserializeMap(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private Instant parseInstant(String iso) {
        return (iso == null || iso.isBlank()) ? null : Instant.parse(iso);
    }

    private String nonNull(String s) {
        return s == null ? "" : s.trim();
    }

    private String emptyToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
